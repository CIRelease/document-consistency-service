package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.text.ExtractedChunk;
import com.manish.consistency.service.text.SpreadsheetReader;
import com.manish.consistency.service.text.XlsxTextExtractor;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The sheet-level rules of {@link SpreadsheetFactExtractor}: a unit in the title rows, period-oriented sheets and
 * code-like row labels. Each test builds its own small workbook.
 */
class SpreadsheetLayoutRulesTest {

	// --- 1. Sheet-level unit from the title rows -------------------------------------------------------------------

	@Test
	void titleRowUnitAppliesToNumbersWhoseHeaderHasNoTokenOfItsOwn() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("P&L");
			sheet.createRow(0).createCell(0).setCellValue("Management accounts — Profit and loss (£000)");
			text(sheet.createRow(1), "Line", "Apr-25", "FY2026", "Budget (€k)", "Margin", "Closed");
			XSSFRow revenue = sheet.createRow(2);
			revenue.createCell(0).setCellValue("Revenue");
			revenue.createCell(1).setCellValue(2322);
			revenue.createCell(2).setCellValue(61900);
			revenue.createCell(3).setCellValue(50);
			revenue.createCell(4).setCellValue(0.42);
			revenue.getCell(4).setCellStyle(style(workbook, "0%"));
			revenue.createCell(5).setCellValue(LocalDateTime.of(2026, 4, 30, 0, 0));
			revenue.getCell(5).setCellStyle(style(workbook, "yyyy-mm-dd"));
		});

		assertThat(fact(result, "Revenue", "FY2026").value().type()).isEqualTo(FactValueType.MONEY);
		assertThat(fact(result, "Revenue", "FY2026").value().number()).isEqualByComparingTo("61900000");
		assertThat(fact(result, "Revenue", "FY2026").value().unit()).isEqualTo("GBP");
		assertThat(fact(result, "Revenue", "Apr-25").value().number()).isEqualByComparingTo("2322000");
		assertThat(fact(result, "Revenue", "Budget").value().number()).as("the column's own token wins")
				.isEqualByComparingTo("50000");
		assertThat(fact(result, "Revenue", "Budget").value().unit()).isEqualTo("EUR");
		assertThat(fact(result, "Revenue", "Margin").value().type()).as("never on percentages")
				.isEqualTo(FactValueType.PERCENT);
		assertThat(fact(result, "Revenue", "Margin").value().unit()).isNull();
		assertThat(fact(result, "Revenue", "Closed").value().type()).as("never on dates").isEqualTo(FactValueType.DATE);
		assertThat(result.sheets()).singleElement().satisfies(summary -> {
			assertThat(summary.sheetUnit()).isEqualTo("GBP × 1000");
			assertThat(summary.moneyFacts()).isEqualTo(3);
			assertThat(summary.periodOriented()).isFalse();
		});
	}

	@Test
	void sheetWithoutATitleUnitKeepsPlainNumbers() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Staff");
			sheet.createRow(0).createCell(0).setCellValue("Headcount by site");
			text(sheet.createRow(1), "Site", "FY2026");
			number(sheet.createRow(2), "Wakefield", 212);
		});

		assertThat(fact(result, "Wakefield", "FY2026").value().type()).isEqualTo(FactValueType.NUMBER);
		assertThat(result.sheets().get(0).sheetUnit()).isNull();
	}

	// --- 2. Period-oriented sheets -----------------------------------------------------------------------------------

	@Test
	void periodRowLabelsSwapAttributeAndQualifier() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Monthly");
			sheet.createRow(0).createCell(0).setCellValue("Monthly KPIs (£k)");
			text(sheet.createRow(1), "Month", "Revenue", "Headcount");
			number(sheet.createRow(2), "Apr-25", 410, 212);
			number(sheet.createRow(3), "May-25", 425, 214);
			number(sheet.createRow(4), "FY2026", 5100, 214);
		});

		assertThat(result.sheets().get(0).periodOriented()).isTrue();
		ExtractedFact revenue = fact(result, "Revenue", "May-25");
		assertThat(revenue.attributeKey()).isEqualTo("revenue");
		assertThat(revenue.value().number()).isEqualByComparingTo("425000");
		assertThat(fact(result, "Headcount", "FY2026").value().number())
				.as("the sheet unit is money; this rule does not tell headcount apart").isEqualByComparingTo("214000");
		assertThat(result.facts()).extracting(ExtractedFact::attribute).containsOnly("Revenue", "Headcount");
	}

	@Test
	void periodsOnBothAxesOrNeitherKeepTheDefault() {
		SpreadsheetFactExtractor.Result both = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Both");
			text(sheet.createRow(0), "Year", "2025", "2026");
			number(sheet.createRow(1), "2024", 1, 2);
			number(sheet.createRow(2), "2025", 3, 4);
		});
		SpreadsheetFactExtractor.Result neither = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Neither");
			text(sheet.createRow(0), "Item", "Budget", "Actual");
			number(sheet.createRow(1), "Travel", 10, 12);
		});

		assertThat(both.sheets().get(0).periodOriented()).isFalse();
		assertThat(fact(both, "2024", "2026").value().number()).isEqualByComparingTo("2");
		assertThat(neither.sheets().get(0).periodOriented()).isFalse();
		assertThat(fact(neither, "Travel", "Actual").value().number()).isEqualByComparingTo("12");
	}

	@ParameterizedTest
	@ValueSource(strings = { "Apr-25", "April 2025", "March 2026", "Mar '26", "Sept-25", "FY2026", "FY26", "FY25/26",
			"FY2025-26", "Q1 2026", "Q3 FY26", "2026 Q1", "H1 2026", "2025", "2025-26", "2025/2026" })
	void recognisesPeriods(String label) {
		assertThat(SpreadsheetFactExtractor.isPeriod(label)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Revenue", "April", "CX-26-001", "12", "2025 budget", "Maybe 25", "Q5 2026", "3000" })
	void rejectsNonPeriods(String label) {
		assertThat(SpreadsheetFactExtractor.isPeriod(label)).isFalse();
	}

	// --- 3. Code-like row labels -------------------------------------------------------------------------------------

	@Test
	void codeLikeLabelIsCombinedWithTheNextTextCell() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Register");
			text(sheet.createRow(0), "Ref", "Description", "Status", "Expiry", "Fee (£)");
			XSSFRow permit = sheet.createRow(1);
			text(permit, "CX-26-001", "Boiler permit", "Active");
			permit.createCell(3).setCellValue(LocalDateTime.of(2027, 1, 31, 0, 0));
			permit.getCell(3).setCellStyle(style(workbook, "yyyy-mm-dd"));
			permit.createCell(4).setCellValue(1200);
			number(sheet.createRow(2), "CX-26-002", 0, 0, 0, 300);
			number(sheet.createRow(3), "Waste licence", 0, 0, 0, 450);
		});

		assertThat(fact(result, "CX-26-001 Boiler permit", "Expiry").value().date())
				.isEqualTo(LocalDate.of(2027, 1, 31));
		assertThat(fact(result, "CX-26-001 Boiler permit", "Fee").value().number()).isEqualByComparingTo("1200");
		assertThat(fact(result, "CX-26-001 Boiler permit", "Fee").attributeKey())
				.isEqualTo("cx 26 001 boiler permit");
		assertThat(fact(result, "CX-26-002", "Fee").value().number()).as("no other text cell: the code alone")
				.isEqualByComparingTo("300");
		assertThat(fact(result, "Waste licence", "Fee").value().number()).as("not a code").isEqualByComparingTo("450");
	}

	@ParameterizedTest
	@ValueSource(strings = { "CX-26-001", "SUP-0042", "INC-2025-014", "A1", "12345" })
	void recognisesCodes(String label) {
		assertThat(SpreadsheetFactExtractor.isCode(label)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Revenue", "Site 4", "FY2026", "Apr-25", "Head-office" })
	void rejectsNonCodes(String label) {
		assertThat(SpreadsheetFactExtractor.isCode(label)).isFalse();
	}

	// --- 4. Date cells as row labels ---------------------------------------------------------------------------------

	@Test
	void monthColumnOfDatesIsAPeriodLabelAndTriggersTheSwap() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Energy");
			text(sheet.createRow(0), "Month", "Electricity (kWh)", "Gas (kWh)");
			monthRow(workbook, sheet.createRow(1), null, LocalDate.of(2025, 4, 1), 100, 50);
			monthRow(workbook, sheet.createRow(2), null, LocalDate.of(2025, 5, 1), 110, 55);
		});

		assertThat(result.sheets().get(0).periodOriented()).isTrue();
		assertThat(result.sheets().get(0).labelRule()).isEqualTo("A (dates)");
		assertThat(fact(result, "Electricity (kWh)", "May-25").value().number()).isEqualByComparingTo("110");
		assertThat(result.facts()).noneMatch(fact -> fact.value().type() == FactValueType.DATE);
	}

	@Test
	void subjectAndMonthTogetherPutTheMonthInTheQualifier() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Energy by site");
			text(sheet.createRow(0), "Site", "Month", "Electricity (kWh)");
			monthRow(workbook, sheet.createRow(1), "Wakefield", LocalDate.of(2025, 4, 1), 100);
			monthRow(workbook, sheet.createRow(2), "Wakefield", LocalDate.of(2025, 5, 1), 110);
			monthRow(workbook, sheet.createRow(3), "Derby", LocalDate.of(2025, 4, 1), 70);
		});

		assertThat(result.sheets().get(0).labelRule()).isEqualTo("A+B (dates)");
		assertThat(fact(result, "Wakefield Electricity (kWh)", "May-25").value().number()).isEqualByComparingTo("110");
		assertThat(fact(result, "Derby Electricity (kWh)", "Apr-25").value().number()).isEqualByComparingTo("70");
	}

	@Test
	void dayDatesAfterATextLabelStayValues() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Permits");
			text(sheet.createRow(0), "Permit", "Issued");
			XSSFRow row = sheet.createRow(1);
			row.createCell(0).setCellValue("Discharge consent");
			row.createCell(1).setCellValue(LocalDateTime.of(2024, 9, 15, 0, 0));
			row.getCell(1).setCellStyle(style(workbook, "yyyy-mm-dd"));
		});

		assertThat(fact(result, "Discharge consent", "Issued").value().date()).isEqualTo(LocalDate.of(2024, 9, 15));
	}

	// --- 5. Label column choice and uniqueness -------------------------------------------------------------------------

	@Test
	void leftmostUniqueTextColumnIsTheLabel() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Sites");
			text(sheet.createRow(0), "Region", "Site", "Budget (£)");
			labelled(sheet.createRow(1), List.of("North", "Wakefield"), 500);
			labelled(sheet.createRow(2), List.of("North", "Leeds"), 300);
			labelled(sheet.createRow(3), List.of("Midlands", "Derby"), 200);
		});

		assertThat(result.sheets().get(0).labelRule()).isEqualTo("B");
		assertThat(fact(result, "Leeds", "Budget").value().number()).isEqualByComparingTo("300");
	}

	@Test
	void noUniqueColumnCombinesTheFirstTwoLabelCells() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Certifications");
			text(sheet.createRow(0), "Site", "Certificate", "Fee (£)");
			labelled(sheet.createRow(1), List.of("Wakefield", "ISO 9001"), 900);
			labelled(sheet.createRow(2), List.of("Wakefield", "ISO 14001"), 800);
			labelled(sheet.createRow(3), List.of("Derby", "ISO 9001"), 700);
		});

		assertThat(result.sheets().get(0).labelRule()).isEqualTo("A+B");
		assertThat(fact(result, "Wakefield ISO 14001", "Fee").value().number()).isEqualByComparingTo("800");
		assertThat(fact(result, "Derby ISO 9001", "Fee").value().number()).isEqualByComparingTo("700");
	}

	@Test
	void duplicateRowsGetTheRowReference() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Orders");
			text(sheet.createRow(0), "Customer", "Item", "Qty");
			labelled(sheet.createRow(1), List.of("Acme", "Pump"), 2);
			labelled(sheet.createRow(2), List.of("Acme", "Pump"), 3);
		});

		assertThat(result.sheets().get(0).labelRule()).isEqualTo("A+B+row");
		assertThat(fact(result, "Acme Pump (row 2)", "Qty").value().number()).isEqualByComparingTo("2");
		assertThat(fact(result, "Acme Pump (row 3)", "Qty").value().number()).isEqualByComparingTo("3");
	}

	@Test
	void headersThatWouldCollideKeepTheirTokenOrGetTheCellReference() {
		SpreadsheetFactExtractor.Result tokens = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Prices");
			text(sheet.createRow(0), "Item", "Price (GBP)", "Price (EUR)");
			number(sheet.createRow(1), "Seal", 100, 117);
		});
		SpreadsheetFactExtractor.Result same = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Same");
			text(sheet.createRow(0), "Item", "Price", "Price");
			number(sheet.createRow(1), "Seal", 100, 117);
		});

		assertThat(fact(tokens, "Seal", "Price (GBP)").value().unit()).isEqualTo("GBP");
		assertThat(fact(tokens, "Seal", "Price (EUR)").value().unit()).isEqualTo("EUR");
		assertThat(same.facts()).extracting(ExtractedFact::qualifier).containsExactly("Price (B2)", "Price (C2)");
	}

	// --- 6. Text cells that hold values ------------------------------------------------------------------------------

	@Test
	void textCellsWithMoneyPercentagesOrDatesBecomeFactsAndPlainWordsDoNot() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Authority");
			text(sheet.createRow(0), "Ref", "Decision", "Board", "CEO", "Review");
			text(sheet.createRow(1), "F1", "Capital expenditure", "> £500,000", "≤ £500,000", "31 March 2026");
			text(sheet.createRow(2), "F3", "Operating expenditure", "—", "Unlimited", "n/a");
			text(sheet.createRow(3), "F4", "Discounts", "Yes", "≤ 12.5%", "30");
		});

		ExtractedFact board = fact(result, "F1 Capital expenditure", "Board");
		assertThat(board.value().type()).isEqualTo(FactValueType.MONEY);
		assertThat(board.value().number()).isEqualByComparingTo("500000");
		assertThat(board.value().text()).as("bound kept as written").isEqualTo("> £500,000");
		assertThat(fact(result, "F1 Capital expenditure", "CEO").value().text()).isEqualTo("≤ £500,000");
		assertThat(fact(result, "F1 Capital expenditure", "Review").value().date()).isEqualTo(LocalDate.of(2026, 3, 31));
		assertThat(fact(result, "F4 Discounts", "CEO").value().number()).isEqualByComparingTo("12.5");
		assertThat(result.facts()).hasSize(4);
		assertThat(result.sheets().get(0).textValueFacts()).isEqualTo(4);
	}

	@ParameterizedTest
	@ValueSource(strings = { "≤ £500,000", "> £250,000", "£1,000", "12.5%", "≥ 10%", "31 March 2026", "2026-03-31" })
	void textValuesThatParse(String text) {
		assertThat(SpreadsheetFactExtractor.textValue(text)).isPresent();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Unlimited", "—", "n/a", "Yes", "30", "1.17", "Ex stock", "8 weeks", "March 2026",
			"35 per day" })
	void textThatStaysText(String text) {
		assertThat(SpreadsheetFactExtractor.textValue(text)).isEmpty();
	}

	// --- 7. Header detection with a side note --------------------------------------------------------------------------

	@Test
	void headerRowWithASideNoteAfterAGapIsStillTheHeader() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Units");
			XSSFRow header = sheet.createRow(0);
			text(header, "Model", "Description", "Price (GBP)");
			header.createCell(4).setCellValue("Exchange rate");
			header.createCell(5).setCellValue(1.17);
			XSSFRow row = sheet.createRow(1);
			text(row, "HV-150", "Pump");
			row.createCell(2).setCellValue(6950);
		});

		assertThat(fact(result, "HV-150 Pump", "Price").value().number()).isEqualByComparingTo("6950");
	}

	// --- 8. Precision of formula results ---------------------------------------------------------------------------------

	@Test
	void formulaResultsAreRoundedToSixPlacesButTypedValuesThatDoNotFitAreSkipped() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Ratios");
			text(sheet.createRow(0), "Site", "Recycled (t)", "Landfill (t)", "Rate", "Rate (%)", "Typed");
			XSSFRow row = sheet.createRow(1);
			row.createCell(0).setCellValue("Wakefield");
			row.createCell(1).setCellValue(1);
			row.createCell(2).setCellValue(6);
			row.createCell(3).setCellFormula("B2/(B2+C2)");
			row.createCell(4).setCellFormula("B2/(B2+C2)");
			row.getCell(4).setCellStyle(style(workbook, "0.0%"));
			row.createCell(5).setCellValue(1.0 / 7);
			// Store the cached results, as Excel does when it saves.
			workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();
		});

		assertThat(fact(result, "Wakefield", "Rate").value().number()).as("1/7 rounded half-up")
				.isEqualTo(new BigDecimal("0.142857"));
		assertThat(fact(result, "Wakefield", "Rate (%)").value().type()).isEqualTo(FactValueType.PERCENT);
		assertThat(fact(result, "Wakefield", "Rate (%)").value().number()).isEqualTo(new BigDecimal("14.2857"));
		assertThat(result.facts()).noneMatch(fact -> "Typed".equals(fact.qualifier()));
		assertThat(result.skipped()).as("the typed 1/7 does not fit and is not rounded").isEqualTo(1);
	}

	@Test
	void formulaResultsWithFewPlacesAreUnchanged() {
		SpreadsheetFactExtractor.Result result = extract(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Totals");
			text(sheet.createRow(0), "Line", "Q1", "Q2", "Total");
			XSSFRow row = sheet.createRow(1);
			row.createCell(0).setCellValue("Revenue");
			row.createCell(1).setCellValue(12.25);
			row.createCell(2).setCellValue(13.5);
			row.createCell(3).setCellFormula("B2+C2");
			workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();
		});

		assertThat(fact(result, "Revenue", "Total").value().number()).isEqualTo(new BigDecimal("25.75"));
	}

	// --- helpers -------------------------------------------------------------------------------------------------------

	private static SpreadsheetFactExtractor.Result extract(Consumer<XSSFWorkbook> build) {
		byte[] bytes;
		try (XSSFWorkbook workbook = new XSSFWorkbook()) {
			build.accept(workbook);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			workbook.write(out);
			bytes = out.toByteArray();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		List<ExtractedChunk> extracted = new XlsxTextExtractor(new SpreadsheetReader())
				.extract(new ByteArrayInputStream(bytes));
		List<LlmChunk> chunks = new ArrayList<>();
		for (int i = 0; i < extracted.size(); i++) {
			ExtractedChunk chunk = extracted.get(i);
			chunks.add(new LlmChunk(i + 1, chunk.locationType(), chunk.locationLabel(), chunk.text()));
		}
		SpreadsheetFactExtractor.Result result = new SpreadsheetFactExtractor()
				.extract(new SpreadsheetReader().read(new ByteArrayInputStream(bytes)), chunks);
		// The invariants hold for every rule: quotes are verbatim, and no two facts of a sheet share attribute and
		// qualifier.
		assertThat(result.facts()).allSatisfy(fact ->
				assertThat(chunks.get((int) fact.chunkId() - 1).text()).contains(fact.quote()));
		assertThat(result.facts()).extracting(fact -> fact.entity() + " | " + fact.attribute() + " | " + fact.qualifier())
				.doesNotHaveDuplicates();
		return result;
	}

	private static void monthRow(XSSFWorkbook workbook, XSSFRow row, String site, LocalDate month, double... values) {
		int column = 0;
		if (site != null) {
			row.createCell(column++).setCellValue(site);
		}
		row.createCell(column).setCellValue(month.atStartOfDay());
		row.getCell(column).setCellStyle(style(workbook, "mmm-yy"));
		for (double value : values) {
			row.createCell(++column).setCellValue(value);
		}
	}

	/** Text label cells from column A, then numbers. */
	private static void labelled(XSSFRow row, List<String> labels, double... values) {
		for (int i = 0; i < labels.size(); i++) {
			row.createCell(i).setCellValue(labels.get(i));
		}
		for (int i = 0; i < values.length; i++) {
			row.createCell(labels.size() + i).setCellValue(values[i]);
		}
	}

	private static ExtractedFact fact(SpreadsheetFactExtractor.Result result, String attribute, String qualifier) {
		return result.facts().stream()
				.filter(fact -> fact.attribute().equals(attribute) && qualifier.equals(fact.qualifier()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No fact " + attribute + " / " + qualifier + " in "
						+ result.facts().stream().map(f -> f.attribute() + " / " + f.qualifier()).toList()));
	}

	private static CellStyle style(XSSFWorkbook workbook, String format) {
		CellStyle style = workbook.createCellStyle();
		style.setDataFormat(workbook.createDataFormat().getFormat(format));
		return style;
	}

	private static void text(XSSFRow row, String... values) {
		for (int i = 0; i < values.length; i++) {
			row.createCell(i).setCellValue(values[i]);
		}
	}

	/** A text label in column A, then numbers; a zero leaves the cell blank. */
	private static void number(XSSFRow row, String label, double... values) {
		row.createCell(0).setCellValue(label);
		for (int i = 0; i < values.length; i++) {
			if (values[i] != 0) {
				row.createCell(i + 1).setCellValue(values[i]);
			}
		}
	}
}
