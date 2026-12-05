package com.manish.consistency.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.model.Fact;
import com.manish.consistency.model.FactCategory;
import com.manish.consistency.model.FactSource;
import com.manish.consistency.model.FactValue;
import com.manish.consistency.model.FactValueType;
import com.manish.consistency.model.LocationType;

/**
 * Reads facts from spreadsheet cells in code, without the LLM. Generic rules only:
 * <ul>
 * <li>Only rows below the header row. The row label is the row's first text cell; rows without one are skipped.</li>
 * <li>Every number or date cell other than the label is one fact: entity = sheet name, attribute = row label,
 * qualifier = column header (both without a currency and scale token such as "(£m)"). Rows are usually line items
 * and columns periods or versions, so the attribute matches the way prose facts are written ("revenue", qualifier
 * "FY2025") and the qualifier tells a row's cells apart.</li>
 * <li>A currency symbol in the cell, or a currency token in the column header or row label (e.g. "£m", "(€000)",
 * "USD bn"), makes it MONEY; the header's scale is applied exactly, so 12.1 under "£m" is 12100000 GBP. A cell
 * shown with "%" is PERCENT in percentage points (0.125 → 12.5). Other numbers keep their exact stored value.</li>
 * <li>The quote is the cell's {@code Header: value} text from the row's chunk.</li>
 * </ul>
 * Pure logic.
 */
public class SpreadsheetFactExtractor {

	/** A currency with an optional scale, e.g. "£m", "£ 000", "(€k)", "USD millions". */
	private static final Pattern CURRENCY_TOKEN = Pattern.compile(
			"(£|€|US\\$|\\$|\\bGBP\\b|\\bEUR\\b|\\bUSD\\b)\\s*"
					+ "('?000s?|thousands?|millions?|billions?|mn|bn|k|m|b)?(?![\\p{L}\\d])",
			Pattern.CASE_INSENSITIVE);
	/** The same token as it appears in a label, with any brackets around it. */
	private static final Pattern UNIT_IN_LABEL = Pattern.compile("[(\\[]?\\s*" + CURRENCY_TOKEN.pattern()
			+ "\\s*[)\\]]?", Pattern.CASE_INSENSITIVE);
	private static final Pattern CELL_CURRENCY = Pattern.compile("(£|€|US\\$|\\$)");
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	/**
	 * @param facts   the facts found
	 * @param skipped number or date cells not turned into facts (no row label, no chunk, or a value that does not fit)
	 */
	public record Result(List<ExtractedFact> facts, int skipped) {

		public Result {
			facts = List.copyOf(facts);
		}
	}

	/**
	 * @param spreadsheet the workbook, read again from the stored file
	 * @param chunks      the document's stored chunks; spreadsheet rows are matched to them by location label
	 */
	public Result extract(Spreadsheet spreadsheet, List<LlmChunk> chunks) {
		Map<String, List<LlmChunk>> chunksByLabel = new LinkedHashMap<>();
		for (LlmChunk chunk : chunks) {
			if (chunk.type() == LocationType.SHEET_CELL) {
				chunksByLabel.computeIfAbsent(chunk.locationLabel(), label -> new ArrayList<>()).add(chunk);
			}
		}
		List<ExtractedFact> facts = new ArrayList<>();
		int skipped = 0;
		for (Spreadsheet.Sheet sheet : spreadsheet.sheets()) {
			for (Spreadsheet.Row row : sheet.rows()) {
				if (sheet.headerRowNumber() != null && row.rowNumber() <= sheet.headerRowNumber()) {
					continue;
				}
				Spreadsheet.Cell label = row.cells().stream()
						.filter(cell -> cell.valueType() == Spreadsheet.ValueType.TEXT).findFirst().orElse(null);
				List<LlmChunk> rowChunks = chunksByLabel.getOrDefault(
						ExtractedChunk.storedLabel(XlsxTextExtractor.locationOf(sheet, row)), List.of());
				for (Spreadsheet.Cell cell : row.cells()) {
					if (cell.valueType() != Spreadsheet.ValueType.NUMBER
							&& cell.valueType() != Spreadsheet.ValueType.DATE) {
						continue;
					}
					Optional<ExtractedFact> fact = label == null || cell.columnHeader() == null
							? Optional.empty()
							: toFact(sheet, label, cell, rowChunks);
					if (fact.isPresent()) {
						facts.add(fact.get());
					}
					else {
						skipped++;
					}
				}
			}
		}
		return new Result(facts, skipped);
	}

	private static Optional<ExtractedFact> toFact(Spreadsheet.Sheet sheet, Spreadsheet.Cell label,
			Spreadsheet.Cell cell, List<LlmChunk> rowChunks) {
		String cellText = XlsxTextExtractor.cellText(cell);
		LlmChunk chunk = null;
		String quote = null;
		for (LlmChunk candidate : rowChunks) {
			quote = QuoteMatcher.find(candidate.text(), cellText).orElse(null);
			if (quote != null) {
				chunk = candidate;
				break;
			}
		}
		if (chunk == null) {
			return Optional.empty();
		}
		Optional<FactValue> value = value(cell, label.displayValue());
		if (value.isEmpty()) {
			return Optional.empty();
		}
		String attribute = shorten(withoutUnit(label.displayValue()));
		String attributeKey = AttributeKeys.of(attribute);
		if (attributeKey.isEmpty()) {
			return Optional.empty();
		}
		FactCategory category = switch (value.get().type()) {
			case MONEY -> FactCategory.FINANCIAL;
			case DATE -> FactCategory.DATE_DEADLINE;
			default -> FactCategory.OTHER;
		};
		return Optional.of(new ExtractedFact(chunk.id(), category, shorten(sheet.name()), attribute, attributeKey,
				shorten(withoutUnit(cell.columnHeader())), value.get(), quote, FactSource.SPREADSHEET));
	}

	/**
	 * The label without its currency and scale token ("Revenue (£m)" → "Revenue"), which is already part of the
	 * value, so the attribute matches the way prose names it. Unchanged if nothing else would be left.
	 */
	static String withoutUnit(String label) {
		String stripped = UNIT_IN_LABEL.matcher(label).replaceAll(" ").replaceAll("\\s+", " ")
				.replaceAll("[\\s,:;\\-–]+$", "").strip();
		return stripped.isEmpty() ? label.strip() : stripped;
	}

	private static Optional<FactValue> value(Spreadsheet.Cell cell, String rowLabel) {
		String display = shortenValue(cell.displayValue());
		if (cell.valueType() == Spreadsheet.ValueType.DATE) {
			try {
				return Optional.of(new FactValue(FactValueType.DATE, display, null, null,
						LocalDate.parse(cell.rawValue()), null));
			}
			catch (DateTimeParseException ex) {
				// A date with a time of day: kept as written.
				return Optional.of(FactValue.text(display));
			}
		}
		BigDecimal raw = new BigDecimal(cell.rawValue());
		if (display.strip().endsWith("%")) {
			return ValueNormaliser.exact(FactValueType.PERCENT, display, raw.multiply(HUNDRED), null);
		}
		Matcher inCell = CELL_CURRENCY.matcher(display);
		Matcher inHeader = CURRENCY_TOKEN.matcher(cell.columnHeader());
		Matcher inLabel = CURRENCY_TOKEN.matcher(rowLabel);
		Matcher context = inHeader.find() ? inHeader : inLabel.find() ? inLabel : null;
		String currency = inCell.find() ? ValueNormaliser.currencyCode(inCell.group(1))
				: context == null ? null : ValueNormaliser.currencyCode(context.group(1));
		if (currency == null) {
			return ValueNormaliser.exact(FactValueType.NUMBER, display, raw, null);
		}
		BigDecimal scale = context == null ? BigDecimal.ONE : scale(context.group(2));
		return ValueNormaliser.exact(FactValueType.MONEY, display, raw.multiply(scale), currency);
	}

	/** "000", "'000s", "k", "m", "millions", … as a multiplier; one when absent or unknown. */
	private static BigDecimal scale(String token) {
		if (token == null) {
			return BigDecimal.ONE;
		}
		String t = token.toLowerCase(Locale.ROOT).replace("'", "");
		if (t.length() > 1 && t.endsWith("s")) {
			t = t.substring(0, t.length() - 1);
		}
		BigDecimal scale = ValueNormaliser.scale(t);
		return scale == null ? BigDecimal.ONE : scale;
	}

	private static String shorten(String text) {
		String value = text.strip();
		return value.length() <= Fact.MAX_LABEL_LENGTH ? value : value.substring(0, Fact.MAX_LABEL_LENGTH - 1) + "…";
	}

	private static String shortenValue(String text) {
		return text.length() <= Fact.MAX_VALUE_TEXT_LENGTH ? text
				: text.substring(0, Fact.MAX_VALUE_TEXT_LENGTH - 1) + "…";
	}
}
