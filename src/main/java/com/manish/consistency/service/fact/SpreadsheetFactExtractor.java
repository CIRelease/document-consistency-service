package com.manish.consistency.service.fact;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.manish.consistency.model.document.LocationType;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.text.ExtractedChunk;
import com.manish.consistency.service.text.Spreadsheet;
import com.manish.consistency.service.text.XlsxTextExtractor;
import org.apache.poi.ss.util.CellReference;

/**
 * Reads facts from spreadsheet cells in code, without the LLM. Generic rules only, applied per sheet to the rows below
 * the header row:
 * <ul>
 * <li><b>Value cells</b>: numbers, dates, and text cells that parse cleanly as money (with a currency), a percentage
 * or a full date ("≤ £500,000", "12.5%", "31 March 2026"). Plain words are ignored. Each value cell is one fact.</li>
 * <li><b>Label columns</b>: text columns that hold no values, plus date columns of row labels (a month column: all
 * dates the first of a month, or the leftmost label column), left of the first number column. Date labels are
 * shown like "Apr-25" and count as periods.</li>
 * <li><b>Row label</b>: the leftmost label column whose values are unique within the sheet. If none is, the first two
 * label cells of the row together; if that is still not unique, those plus the row reference.</li>
 * <li><b>Code-like labels</b> (no spaces, a digit, not a period, e.g. "CX-26-001") are followed by the row's next
 * text cell, so the attribute says what the code is.</li>
 * <li><b>Attribute and qualifier</b>: normally attribute = row label, qualifier = column header. When most row
 * labels are periods and most column headers are not, they swap (attribute = column header, qualifier = period).
 * When a label combines a subject and a period ("Wakefield", "Apr-23"), attribute = subject and column header,
 * qualifier = period. A header's currency token such as "(£m)" is dropped unless that would make two headers
 * equal.</li>
 * <li><b>Uniqueness</b>: two facts of a sheet never share attribute and qualifier; any that would get the cell
 * reference added to the qualifier.</li>
 * <li><b>Money</b>: a currency symbol in the cell, or a currency token (e.g. "£m", "(€000)", "USD bn") in the column
 * header, the row label or, failing both, a title row above the header (e.g. "Profit and loss (£000)") makes a
 * number MONEY, with the token's scale applied exactly. Header beats row label beats sheet. Percentages and dates
 * never take a currency. A cell shown with "%" is PERCENT in percentage points (0.125 → 12.5).</li>
 * <li><b>Precision</b>: a formula's cached result is rounded half-up to 6 decimal places (its display is already
 * rounded); a typed value is kept exactly, and skipped if it does not fit DECIMAL(20,6).</li>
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
	/** Decimal places of {@code fact.value_number} (DECIMAL(20,6)); formula results are rounded to it. */
	private static final int FORMULA_SCALE = 6;
	private static final DateTimeFormatter MONTH_LABEL = DateTimeFormatter.ofPattern("MMM-yy", Locale.UK);

	private static final String MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|"
			+ "aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)";
	private static final String YEAR = "'?(?:\\d{2}|\\d{4})";
	/** Labels that name a period: "Apr-25", "March 2026", "FY2026", "FY25/26", "Q1 2026", "2026 Q1", "2025", "2025-26". */
	private static final List<Pattern> PERIODS = List.of(
			Pattern.compile("^" + MONTH + "\\.?[\\s\\-/]*" + YEAR + "$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^FY\\s*" + YEAR + "(?:\\s*[/\\-–]\\s*" + YEAR + ")?$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^(?:Q[1-4]|H[12])[\\s\\-]*(?:FY)?\\s*" + YEAR + "$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^(?:FY)?\\s*\\d{4}[\\s\\-]*(?:Q[1-4]|H[12])$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^(?:19|20)\\d{2}(?:\\s*[/\\-–]\\s*(?:\\d{2}|(?:19|20)\\d{2}))?$"));
	private static final Pattern CODE = Pattern.compile("^(?=\\S*\\d)\\S+$");

	/**
	 * @param facts   the facts found
	 * @param skipped value cells not turned into facts (no row label, no header, no chunk, or a value that does not fit)
	 * @param sheets  what was decided for each sheet, in workbook order
	 */
	public record Result(List<ExtractedFact> facts, int skipped, List<SheetSummary> sheets) {

		public Result {
			facts = List.copyOf(facts);
			sheets = List.copyOf(sheets);
		}
	}

	/**
	 * @param periodOriented whether row labels were read as periods (attribute and qualifier swapped)
	 * @param sheetUnit      the currency and scale found in the title rows, e.g. "GBP × 1000", or {@code null}
	 * @param labelRule      how row labels were formed: a column ("A"), two cells ("A+B"), plus the row ("A+B+row"),
	 *                       or "none"; "(dates)" when a label column holds dates
	 * @param facts          facts found on the sheet
	 * @param moneyFacts     of which MONEY
	 * @param textValueFacts of which read from text cells
	 */
	public record SheetSummary(String sheet, boolean periodOriented, String sheetUnit, String labelRule, int facts,
			int moneyFacts, int textValueFacts) {
	}

	/** A currency and its scale, from a token such as "(£000)". */
	private record Unit(String currency, BigDecimal scale) {

		String describe() {
			return scale.compareTo(BigDecimal.ONE) == 0 ? currency : currency + " × " + scale.toPlainString();
		}
	}

	/** One part of a row label: its text, whether it names a period, and its column. */
	private record LabelPart(String text, boolean period, int column) {
	}

	/** A fact before the uniqueness pass, with the cell it came from. */
	private record Pending(ExtractedFact fact, Spreadsheet.Cell cell, boolean fromText) {
	}

	/** Everything decided for one sheet before facts are made. */
	private record SheetPlan(Unit unit, List<Spreadsheet.Row> factRows, Map<Integer, List<LabelPart>> labels,
			Map<String, FactValue> textValues, Set<Integer> dateLabelColumns, Set<Integer> plainTextColumns,
			Map<String, String> headerNames, boolean periodOriented, String labelRule, boolean codeRule) {

		boolean isValue(Spreadsheet.Cell cell) {
			return switch (cell.valueType()) {
				case NUMBER -> true;
				case DATE -> !dateLabelColumns.contains(cell.columnIndex());
				case TEXT -> textValues.containsKey(cell.ref());
				default -> false;
			};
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
		List<SheetSummary> summaries = new ArrayList<>();
		int skipped = 0;
		for (Spreadsheet.Sheet sheet : spreadsheet.sheets()) {
			SheetPlan plan = plan(sheet);
			List<Pending> pending = new ArrayList<>();
			for (Spreadsheet.Row row : dataRows(sheet)) {
				List<LabelPart> label = plan.labels().get(row.rowNumber());
				List<LlmChunk> rowChunks = chunksByLabel.getOrDefault(
						ExtractedChunk.storedLabel(XlsxTextExtractor.locationOf(sheet, row)), List.of());
				for (Spreadsheet.Cell cell : row.cells()) {
					if (!plan.isValue(cell) || isLabelCell(label, cell)) {
						continue;
					}
					Optional<ExtractedFact> fact = label == null || cell.columnHeader() == null
							? Optional.empty()
							: toFact(sheet, plan, row, label, cell, rowChunks);
					if (fact.isPresent()) {
						pending.add(new Pending(fact.get(), cell, cell.valueType() == Spreadsheet.ValueType.TEXT));
					}
					else {
						skipped++;
					}
				}
			}
			List<ExtractedFact> sheetFacts = makeUnique(pending);
			facts.addAll(sheetFacts);
			summaries.add(new SheetSummary(sheet.name(), plan.periodOriented(),
					plan.unit() == null ? null : plan.unit().describe(), plan.labelRule(), sheetFacts.size(),
					(int) sheetFacts.stream().filter(f -> f.value().type() == FactValueType.MONEY).count(),
					(int) pending.stream().filter(Pending::fromText).count()));
		}
		return new Result(facts, skipped, summaries);
	}

	// --- planning a sheet -----------------------------------------------------------------------------------------------

	private static SheetPlan plan(Spreadsheet.Sheet sheet) {
		Unit unit = titleUnit(sheet);
		List<Spreadsheet.Row> data = dataRows(sheet);

		Map<String, FactValue> textValues = new HashMap<>();
		Set<Integer> valueColumns = new HashSet<>();
		TreeSet<Integer> numberColumns = new TreeSet<>();
		Map<Integer, List<Spreadsheet.Cell>> cellsByColumn = new HashMap<>();
		for (Spreadsheet.Row row : data) {
			for (Spreadsheet.Cell cell : row.cells()) {
				cellsByColumn.computeIfAbsent(cell.columnIndex(), column -> new ArrayList<>()).add(cell);
				if (cell.valueType() == Spreadsheet.ValueType.NUMBER) {
					valueColumns.add(cell.columnIndex());
					numberColumns.add(cell.columnIndex());
				}
				else if (cell.valueType() == Spreadsheet.ValueType.TEXT) {
					textValue(cell.displayValue()).ifPresent(value -> {
						textValues.put(cell.ref(), value);
						valueColumns.add(cell.columnIndex());
						numberColumns.add(cell.columnIndex());
					});
				}
			}
		}
		int firstValueColumn = numberColumns.isEmpty() ? Integer.MAX_VALUE : numberColumns.first();

		Set<Integer> plainTextColumns = new TreeSet<>();
		Set<Integer> dateLabelColumns = new TreeSet<>();
		for (Map.Entry<Integer, List<Spreadsheet.Cell>> entry : new TreeMap<>(cellsByColumn).entrySet()) {
			int column = entry.getKey();
			List<Spreadsheet.Cell> cells = entry.getValue();
			if (!valueColumns.contains(column)
					&& cells.stream().allMatch(cell -> cell.valueType() == Spreadsheet.ValueType.TEXT)) {
				plainTextColumns.add(column);
			}
			else if (column < firstValueColumn
					&& cells.stream().allMatch(cell -> cell.valueType() == Spreadsheet.ValueType.DATE)
					&& (plainTextColumns.isEmpty() || cells.stream().allMatch(SpreadsheetFactExtractor::firstOfMonth))) {
				dateLabelColumns.add(column);
			}
		}
		List<Integer> labelColumns = new ArrayList<>(new TreeSet<>(union(plainTextColumns, dateLabelColumns)));

		// Rows that hold a value and at least one label cell; only these need (and get) labels.
		List<Spreadsheet.Row> factRows = new ArrayList<>();
		for (Spreadsheet.Row row : data) {
			boolean hasValue = row.cells().stream().anyMatch(cell -> cell.valueType() == Spreadsheet.ValueType.NUMBER
					|| (cell.valueType() == Spreadsheet.ValueType.DATE && !dateLabelColumns.contains(cell.columnIndex()))
					|| textValues.containsKey(cell.ref()));
			if (hasValue && !labelCells(row, labelColumns, dateLabelColumns).isEmpty()) {
				factRows.add(row);
			}
		}

		Map<Integer, List<LabelPart>> labels = new HashMap<>();
		String labelRule = "none";
		boolean codeRule = false;
		Integer unique = labelColumns.stream().filter(column -> uniqueColumn(factRows, column, dateLabelColumns))
				.findFirst().orElse(null);
		if (unique != null) {
			for (Spreadsheet.Row row : factRows) {
				labels.put(row.rowNumber(), List.of(part(cellAt(row, unique), dateLabelColumns)));
			}
			labelRule = letter(unique);
			codeRule = true;
		}
		else if (!factRows.isEmpty()) {
			Map<Integer, List<LabelPart>> pairs = new HashMap<>();
			for (Spreadsheet.Row row : factRows) {
				List<LabelPart> parts = labelCells(row, labelColumns, dateLabelColumns);
				pairs.put(row.rowNumber(), parts.subList(0, Math.min(2, parts.size())));
			}
			List<String> joined = pairs.values().stream().map(SpreadsheetFactExtractor::joined).toList();
			boolean pairsUnique = new HashSet<>(joined).size() == joined.size();
			for (Spreadsheet.Row row : factRows) {
				List<LabelPart> parts = new ArrayList<>(pairs.get(row.rowNumber()));
				if (!pairsUnique) {
					parts.add(new LabelPart("(row " + row.rowNumber() + ")", false, Integer.MAX_VALUE));
				}
				labels.put(row.rowNumber(), parts);
			}
			labelRule = pairs.values().stream().map(parts -> parts.stream().map(p -> letter(p.column()))
					.collect(Collectors.joining("+"))).distinct().sorted().collect(Collectors.joining(" / "))
					+ (pairsUnique ? "" : "+row");
		}
		if (!dateLabelColumns.isEmpty() && !factRows.isEmpty()) {
			labelRule += " (dates)";
		}

		// Column header names: the currency token is dropped unless that makes two headers equal.
		Set<String> rawHeaders = new LinkedHashSet<>();
		for (Spreadsheet.Row row : factRows) {
			for (Spreadsheet.Cell cell : row.cells()) {
				if (cell.columnHeader() != null) {
					rawHeaders.add(cell.columnHeader());
				}
			}
		}
		Map<String, Long> strippedCounts = rawHeaders.stream()
				.collect(Collectors.groupingBy(SpreadsheetFactExtractor::withoutUnit, Collectors.counting()));
		Map<String, String> headerNames = new HashMap<>();
		for (String header : rawHeaders) {
			String stripped = withoutUnit(header);
			headerNames.put(header, strippedCounts.get(stripped) > 1 ? header.strip() : stripped);
		}

		long periodRows = factRows.stream().map(row -> labels.get(row.rowNumber()))
				.filter(parts -> parts.stream().allMatch(LabelPart::period)).count();
		Set<String> valueHeaders = new LinkedHashSet<>();
		for (Spreadsheet.Row row : factRows) {
			for (Spreadsheet.Cell cell : row.cells()) {
				if (cell.columnHeader() != null && (cell.valueType() == Spreadsheet.ValueType.NUMBER
						|| textValues.containsKey(cell.ref())
						|| (cell.valueType() == Spreadsheet.ValueType.DATE
								&& !dateLabelColumns.contains(cell.columnIndex())))) {
					valueHeaders.add(cell.columnHeader());
				}
			}
		}
		boolean periodOriented = !factRows.isEmpty() && periodRows * 2 > factRows.size()
				&& !mostlyPeriods(valueHeaders);
		return new SheetPlan(unit, factRows, labels, textValues, dateLabelColumns, plainTextColumns, headerNames,
				periodOriented, labelRule, codeRule);
	}

	/** A currency and scale in the title rows above the header, e.g. "Profit and loss (£000)". */
	private static Unit titleUnit(Spreadsheet.Sheet sheet) {
		if (sheet.headerRowNumber() == null) {
			return null;
		}
		for (Spreadsheet.Row row : sheet.rows()) {
			if (row.rowNumber() >= sheet.headerRowNumber()) {
				break;
			}
			for (Spreadsheet.Cell cell : row.cells()) {
				Unit unit = cell.valueType() == Spreadsheet.ValueType.TEXT ? unitIn(cell.displayValue()) : null;
				if (unit != null) {
					return unit;
				}
			}
		}
		return null;
	}

	/**
	 * A text cell's value, if it parses cleanly as money with a currency, a percentage or a full date; plain words,
	 * bare numbers and rates without a currency stay text.
	 */
	static Optional<FactValue> textValue(String text) {
		FactValue money = ValueNormaliser.normalise(text, FactValueType.MONEY);
		if (money.type() == FactValueType.MONEY && money.unit() != null && !money.unit().startsWith("/")) {
			return Optional.of(money);
		}
		FactValue percent = ValueNormaliser.normalise(text, FactValueType.PERCENT);
		if (percent.type() == FactValueType.PERCENT) {
			return Optional.of(percent);
		}
		FactValue date = ValueNormaliser.normalise(text, FactValueType.DATE);
		return date.type() == FactValueType.DATE ? Optional.of(date) : Optional.empty();
	}

	private static boolean uniqueColumn(List<Spreadsheet.Row> rows, int column, Set<Integer> dateLabelColumns) {
		Set<String> seen = new HashSet<>();
		for (Spreadsheet.Row row : rows) {
			Spreadsheet.Cell cell = cellAt(row, column);
			if (cell == null || !seen.add(part(cell, dateLabelColumns).text())) {
				return false;
			}
		}
		return !rows.isEmpty();
	}

	private static List<LabelPart> labelCells(Spreadsheet.Row row, List<Integer> labelColumns,
			Set<Integer> dateLabelColumns) {
		return row.cells().stream().filter(cell -> labelColumns.contains(cell.columnIndex()))
				.map(cell -> part(cell, dateLabelColumns)).toList();
	}

	private static LabelPart part(Spreadsheet.Cell cell, Set<Integer> dateLabelColumns) {
		if (dateLabelColumns.contains(cell.columnIndex())) {
			return new LabelPart(dateLabel(cell), true, cell.columnIndex());
		}
		String text = cell.displayValue().strip();
		return new LabelPart(text, isPeriod(text), cell.columnIndex());
	}

	/** "Apr-25" for the first of a month, otherwise the ISO date. */
	private static String dateLabel(Spreadsheet.Cell cell) {
		try {
			LocalDate date = LocalDate.parse(cell.rawValue());
			return date.getDayOfMonth() == 1 ? MONTH_LABEL.format(date) : date.toString();
		}
		catch (DateTimeParseException ex) {
			return cell.displayValue();
		}
	}

	private static boolean firstOfMonth(Spreadsheet.Cell cell) {
		try {
			return LocalDate.parse(cell.rawValue()).getDayOfMonth() == 1;
		}
		catch (DateTimeParseException ex) {
			return false;
		}
	}

	private static boolean isLabelCell(List<LabelPart> label, Spreadsheet.Cell cell) {
		return label != null && label.stream().anyMatch(part -> part.column() == cell.columnIndex());
	}

	// --- making facts --------------------------------------------------------------------------------------------------

	private static Optional<ExtractedFact> toFact(Spreadsheet.Sheet sheet, SheetPlan plan, Spreadsheet.Row row,
			List<LabelPart> label, Spreadsheet.Cell cell, List<LlmChunk> rowChunks) {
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
		String labelText = joined(label);
		Optional<FactValue> value = cell.valueType() == Spreadsheet.ValueType.TEXT
				? Optional.of(withShortText(plan.textValues().get(cell.ref())))
				: value(cell, labelText, plan.unit());
		if (value.isEmpty()) {
			return Optional.empty();
		}
		String header = plan.headerNames().getOrDefault(cell.columnHeader(), withoutUnit(cell.columnHeader()));
		String subject = label.stream().filter(part -> !part.period()).map(LabelPart::text)
				.collect(Collectors.joining(" "));
		String period = label.stream().filter(LabelPart::period).map(LabelPart::text).collect(Collectors.joining(" "));
		if (plan.codeRule() && label.size() == 1 && !label.get(0).period()) {
			subject = withCode(row, plan, label.get(0));
		}
		String attribute;
		String qualifier;
		if (subject.isEmpty()) {
			attribute = plan.periodOriented() ? header : period;
			qualifier = plan.periodOriented() ? period : header;
		}
		else if (!period.isEmpty()) {
			attribute = withoutUnit(subject) + " " + header;
			qualifier = period;
		}
		else if (plan.periodOriented()) {
			attribute = header;
			qualifier = subject;
		}
		else {
			attribute = withoutUnit(subject);
			qualifier = header;
		}
		attribute = shorten(attribute);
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
				shorten(qualifier), value.get(), quote, FactSource.SPREADSHEET));
	}

	/** A code-like label with the row's next plain text cell: "CX-26-001 Five-axis machining centre". */
	private static String withCode(Spreadsheet.Row row, SheetPlan plan, LabelPart label) {
		if (!isCode(label.text())) {
			return label.text();
		}
		return row.cells().stream()
				.filter(cell -> cell.columnIndex() > label.column() && plan.plainTextColumns().contains(cell.columnIndex()))
				.findFirst()
				.map(next -> label.text() + " " + withoutUnit(next.displayValue()))
				.orElse(label.text());
	}

	/** Facts that would share attribute and qualifier get their cell reference added to the qualifier. */
	private static List<ExtractedFact> makeUnique(List<Pending> pending) {
		Map<String, Integer> counts = new HashMap<>();
		pending.forEach(p -> counts.merge(identity(p.fact()), 1, Integer::sum));
		List<ExtractedFact> facts = new ArrayList<>(pending.size());
		for (Pending p : pending) {
			ExtractedFact fact = p.fact();
			if (counts.get(identity(fact)) > 1) {
				String qualifier = shorten((fact.qualifier() == null ? "" : fact.qualifier() + " ")
						+ "(" + p.cell().ref() + ")");
				fact = new ExtractedFact(fact.chunkId(), fact.category(), fact.entity(), fact.attribute(),
						fact.attributeKey(), qualifier, fact.value(), fact.quote(), fact.source());
			}
			facts.add(fact);
		}
		return facts;
	}

	private static String identity(ExtractedFact fact) {
		return fact.attribute() + "\u0000" + fact.qualifier();
	}

	// --- shared helpers ------------------------------------------------------------------------------------------------

	private static List<Spreadsheet.Row> dataRows(Spreadsheet.Sheet sheet) {
		return sheet.rows().stream()
				.filter(row -> sheet.headerRowNumber() == null || row.rowNumber() > sheet.headerRowNumber())
				.toList();
	}

	private static Spreadsheet.Cell cellAt(Spreadsheet.Row row, int column) {
		return row.cells().stream().filter(cell -> cell.columnIndex() == column).findFirst().orElse(null);
	}

	private static String joined(List<LabelPart> parts) {
		return parts.stream().map(LabelPart::text).collect(Collectors.joining(" "));
	}

	private static Set<Integer> union(Set<Integer> a, Set<Integer> b) {
		Set<Integer> all = new HashSet<>(a);
		all.addAll(b);
		return all;
	}

	private static String letter(int column) {
		return column == Integer.MAX_VALUE ? "row" : CellReference.convertNumToColString(column);
	}

	/** More than half of the labels name a period. */
	private static boolean mostlyPeriods(Collection<String> labels) {
		long periods = labels.stream().filter(SpreadsheetFactExtractor::isPeriod).count();
		return !labels.isEmpty() && periods * 2 > labels.size();
	}

	static boolean isPeriod(String label) {
		String text = label.strip();
		return PERIODS.stream().anyMatch(pattern -> pattern.matcher(text).matches());
	}

	/** No spaces, at least one digit, and not a period: "CX-26-001", "SUP-0042". */
	static boolean isCode(String label) {
		String text = label.strip();
		return CODE.matcher(text).matches() && !isPeriod(text);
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

	private static Optional<FactValue> value(Spreadsheet.Cell cell, String rowLabel, Unit sheetUnit) {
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
		if (cell.formula() && raw.scale() > FORMULA_SCALE) {
			// A formula's cached result carries full floating-point precision (0.586776859504132) while its display
			// is already rounded, so it is rounded to what the column holds. Typed values are never rounded: one
			// that does not fit is skipped.
			raw = raw.setScale(FORMULA_SCALE, RoundingMode.HALF_UP);
		}
		if (display.strip().endsWith("%")) {
			return ValueNormaliser.exact(FactValueType.PERCENT, display, raw.multiply(HUNDRED), null);
		}
		Unit header = unitIn(cell.columnHeader());
		Unit label = unitIn(rowLabel);
		Unit context = header != null ? header : label != null ? label : sheetUnit;
		Matcher inCell = CELL_CURRENCY.matcher(display);
		String currency = inCell.find() ? ValueNormaliser.currencyCode(inCell.group(1))
				: context == null ? null : context.currency();
		if (currency == null) {
			return ValueNormaliser.exact(FactValueType.NUMBER, display, raw, null);
		}
		BigDecimal scale = context == null ? BigDecimal.ONE : context.scale();
		return ValueNormaliser.exact(FactValueType.MONEY, display, raw.multiply(scale), currency);
	}

	/** The first currency token in a text, or {@code null}. */
	private static Unit unitIn(String text) {
		if (text == null) {
			return null;
		}
		Matcher matcher = CURRENCY_TOKEN.matcher(text);
		if (!matcher.find()) {
			return null;
		}
		String currency = ValueNormaliser.currencyCode(matcher.group(1));
		return currency == null ? null : new Unit(currency, scale(matcher.group(2)));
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

	private static FactValue withShortText(FactValue value) {
		return new FactValue(value.type(), shortenValue(value.text()), value.number(), value.unit(), value.date(),
				value.durationMonths());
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
