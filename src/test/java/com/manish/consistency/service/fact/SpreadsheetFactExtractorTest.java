package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.text.ExtractedChunk;
import com.manish.consistency.service.text.Spreadsheet;
import com.manish.consistency.service.text.SpreadsheetReader;
import com.manish.consistency.service.text.XlsxTextExtractor;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SpreadsheetFactExtractorTest {

	private List<LlmChunk> chunks;
	private SpreadsheetFactExtractor.Result result;

	@BeforeEach
	void setUp() throws IOException {
		byte[] workbook = workbook();
		List<ExtractedChunk> extracted = new XlsxTextExtractor(new SpreadsheetReader())
				.extract(new ByteArrayInputStream(workbook));
		chunks = new ArrayList<>();
		for (int i = 0; i < extracted.size(); i++) {
			ExtractedChunk chunk = extracted.get(i);
			chunks.add(new LlmChunk(100 + i, chunk.locationType(), chunk.locationLabel(), chunk.text()));
		}
		Spreadsheet spreadsheet = new SpreadsheetReader().read(new ByteArrayInputStream(workbook));
		result = new SpreadsheetFactExtractor().extract(spreadsheet, chunks);
	}

	@Test
	void headerScaleAndCurrencyAreAppliedExactly() {
		ExtractedFact revenue = fact("Revenue", "FY2024");

		assertThat(revenue.value().type()).isEqualTo(FactValueType.MONEY);
		assertThat(revenue.value().number()).isEqualByComparingTo("11400000");
		assertThat(revenue.value().unit()).isEqualTo("GBP");
		assertThat(revenue.value().text()).isEqualTo("11.4");
		assertThat(revenue.category()).isEqualTo(FactCategory.FINANCIAL);
		assertThat(revenue.entity()).isEqualTo("Finance");
		assertThat(revenue.attribute()).as("currency token removed from the label").isEqualTo("Revenue");
		assertThat(revenue.attributeKey()).isEqualTo("revenue");
		assertThat(revenue.source()).isEqualTo(FactSource.SPREADSHEET);
		assertThat(fact("Revenue", "FY2025").value().number()).isEqualByComparingTo("12100000");
		assertThat(fact("Travel", "Cost").value().number()).as("12.5 under €k").isEqualByComparingTo("12500");
		assertThat(fact("Travel", "Cost").value().unit()).isEqualTo("EUR");
	}

	@Test
	void percentagesAreInPointsAndPlainNumbersExact() {
		assertThat(fact("Margin", "FY2024").value().type()).isEqualTo(FactValueType.PERCENT);
		assertThat(fact("Margin", "FY2024").value().number()).isEqualByComparingTo("12.5");
		assertThat(fact("Margin", "FY2025").value().number()).isEqualByComparingTo("13");
		assertThat(fact("Staff", "FY2025").value().type()).isEqualTo(FactValueType.NUMBER);
		assertThat(fact("Staff", "FY2025").value().number()).isEqualByComparingTo("262");
		assertThat(fact("Staff", "FY2025").category()).isEqualTo(FactCategory.OTHER);
		assertThat(fact("Ratio", "FY2025").value().number()).isEqualTo("1.41");
	}

	@Test
	void currencyInTheCellFormatMakesMoney() {
		ExtractedFact rent = fact("Rent", "FY2025");

		assertThat(rent.value().type()).isEqualTo(FactValueType.MONEY);
		assertThat(rent.value().number()).isEqualByComparingTo("30000");
		assertThat(rent.value().unit()).isEqualTo("GBP");
		assertThat(rent.value().text()).isEqualTo("£30,000");
	}

	@Test
	void datesAreDates() {
		ExtractedFact updated = fact("Revenue", "Updated");

		assertThat(updated.value().type()).isEqualTo(FactValueType.DATE);
		assertThat(updated.value().date()).isEqualTo(LocalDate.of(2026, 3, 31));
		assertThat(updated.category()).isEqualTo(FactCategory.DATE_DEADLINE);
	}

	@Test
	void rowsWithoutATextLabelTitlesHeadersAndTextCellsGiveNoFacts() {
		assertThat(result.facts()).extracting(ExtractedFact::attribute)
				.containsOnly("Revenue", "Margin", "Staff", "Ratio", "Rent", "Travel");
		assertThat(result.skipped()).as("the two cells of the unlabelled row").isEqualTo(2);
	}

	@Test
	void everyQuoteIsVerbatimInItsRowChunk() {
		Map<Long, LlmChunk> byId = chunks.stream().collect(Collectors.toMap(LlmChunk::id, Function.identity()));

		assertThat(result.facts()).allSatisfy(fact -> {
			LlmChunk chunk = byId.get(fact.chunkId());
			assertThat(chunk.text()).contains(fact.quote());
			assertThat(chunk.text()).contains(fact.attribute());
		});
		assertThat(fact("Revenue", "FY2024").quote()).isEqualTo("FY2024: 11.4");
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource(delimiter = ';', value = {
			"Revenue (£m); Revenue",
			"Cost (€k); Cost",
			"Budget £000; Budget",
			"Spend [USD millions]; Spend",
			"£m; £m",
			"Staff; Staff",
	})
	void unitTokensAreRemovedFromLabels(String label, String expected) {
		assertThat(SpreadsheetFactExtractor.withoutUnit(label)).isEqualTo(expected);
	}

	private ExtractedFact fact(String attribute, String qualifier) {
		return result.facts().stream()
				.filter(fact -> fact.attribute().equals(attribute) && qualifier.equals(fact.qualifier()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No fact " + attribute + " / " + qualifier + " in " + result));
	}

	private static byte[] workbook() throws IOException {
		try (XSSFWorkbook workbook = new XSSFWorkbook()) {
			CellStyle percent = workbook.createCellStyle();
			percent.setDataFormat(workbook.createDataFormat().getFormat("0.0%"));
			CellStyle pounds = workbook.createCellStyle();
			pounds.setDataFormat(workbook.createDataFormat().getFormat("£#,##0"));
			CellStyle date = workbook.createCellStyle();
			date.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));

			XSSFSheet finance = workbook.createSheet("Finance");
			finance.createRow(0).createCell(0).setCellValue("Annual figures 2025");
			text(finance.createRow(1), "Metric", "FY2024", "FY2025", "Updated");
			XSSFRow revenue = finance.createRow(2);
			revenue.createCell(0).setCellValue("Revenue (£m)");
			revenue.createCell(1).setCellValue(11.4);
			revenue.createCell(2).setCellValue(12.1);
			revenue.createCell(3).setCellValue(LocalDateTime.of(2026, 3, 31, 0, 0));
			revenue.getCell(3).setCellStyle(date);
			XSSFRow margin = finance.createRow(3);
			margin.createCell(0).setCellValue("Margin");
			margin.createCell(1).setCellValue(0.125);
			margin.getCell(1).setCellStyle(percent);
			margin.createCell(2).setCellValue(0.13);
			margin.getCell(2).setCellStyle(percent);
			XSSFRow staff = finance.createRow(4);
			staff.createCell(0).setCellValue("Staff");
			staff.createCell(1).setCellValue(250);
			staff.createCell(2).setCellValue(262);
			XSSFRow ratio = finance.createRow(5);
			ratio.createCell(0).setCellValue("Ratio");
			ratio.createCell(2).setCellValue(1.41);
			XSSFRow rent = finance.createRow(6);
			rent.createCell(0).setCellValue("Rent");
			rent.createCell(2).setCellValue(30000);
			rent.getCell(2).setCellStyle(pounds);
			XSSFRow unlabelled = finance.createRow(7);
			unlabelled.createCell(1).setCellValue(100);
			unlabelled.createCell(2).setCellValue(200);
			text(finance.createRow(8), "Notes", "See the appendix");

			XSSFSheet costs = workbook.createSheet("Costs");
			text(costs.createRow(0), "Item", "Cost (€k)");
			XSSFRow travel = costs.createRow(1);
			travel.createCell(0).setCellValue("Travel");
			travel.createCell(1).setCellValue(12.5);

			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			workbook.write(bytes);
			return bytes.toByteArray();
		}
	}

	private static void text(XSSFRow row, String... values) {
		for (int i = 0; i < values.length; i++) {
			row.createCell(i).setCellValue(values[i]);
		}
	}
}
