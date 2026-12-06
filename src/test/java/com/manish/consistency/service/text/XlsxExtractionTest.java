package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.model.document.LocationType;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SpreadsheetReader} (structured cells) and {@link XlsxTextExtractor} (row chunks).
 */
class XlsxExtractionTest {

	private final SpreadsheetReader reader = new SpreadsheetReader();
	private final XlsxTextExtractor extractor = new XlsxTextExtractor(reader);

	/** Title and note rows above a header with a merged cell, then data rows with formats, a date and a formula. */
	private static final byte[] SUMMARY = xlsx(workbook -> {
		XSSFSheet sheet = workbook.createSheet("Summary");
		CellStyle thousands = workbook.createCellStyle();
		thousands.setDataFormat(workbook.createDataFormat().getFormat("#,##0"));
		CellStyle percent = workbook.createCellStyle();
		percent.setDataFormat(workbook.createDataFormat().getFormat("0.0%"));
		CellStyle date = workbook.createCellStyle();
		date.setDataFormat(workbook.createDataFormat().getFormat("dd/mm/yyyy"));

		sheet.createRow(0).createCell(0).setCellValue("Management accounts FY2026");
		sheet.createRow(1).createCell(0).setCellValue("Unaudited");

		XSSFRow header = sheet.createRow(3);
		header.createCell(0).setCellValue("Metric");
		header.createCell(1).setCellValue("FY2026");
		header.createCell(3).setCellValue("Change");
		sheet.addMergedRegion(new CellRangeAddress(3, 3, 1, 2)); // FY2026 covers B and C

		XSSFRow revenue = sheet.createRow(4);
		revenue.createCell(0).setCellValue("Revenue");
		number(revenue, 1, 1200, thousands);
		number(revenue, 2, 1350, thousands);
		number(revenue, 3, 0.125, percent);

		XSSFRow yearEnd = sheet.createRow(5);
		yearEnd.createCell(0).setCellValue("Year end");
		XSSFCell dateCell = yearEnd.createCell(1);
		dateCell.setCellValue(LocalDate.of(2026, 3, 31));
		dateCell.setCellStyle(date);
		XSSFCell formula = yearEnd.createCell(2);
		formula.setCellFormula("B5*2");
		formula.getCTCell().setV("999"); // a cached result that evaluating the formula would not give
	});

	@Test
	void everyRowIsAChunkIncludingTitleAndHeaderRows() {
		List<ExtractedChunk> chunks = extract(SUMMARY);

		assertThat(chunks).extracting(ExtractedChunk::locationType).containsOnly(LocationType.SHEET_CELL);
		assertThat(chunks).extracting(ExtractedChunk::heading).containsOnly("Summary");
		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly(
				"Summary!A1", "Summary!A2", "Summary!A4:D4 (header)", "Summary!A5:D5", "Summary!A6:C6");
		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly(
				"Management accounts FY2026",
				"Unaudited",
				"Metric | FY2026 | Change",
				"Metric: Revenue | FY2026: 1,200 | FY2026: 1,350 | Change: 12.5%",
				"Metric: Year end | FY2026: 2026-03-31 | FY2026: 999");
	}

	@Test
	void headerIsFirstRowWithTwoOrMoreTextCells() {
		Spreadsheet.Sheet sheet = reader.read(new ByteArrayInputStream(SUMMARY)).sheets().get(0);

		assertThat(sheet.headerRowNumber()).isEqualTo(4);
	}

	@Test
	void cellsKeepDisplayAndRawValuesWithHeaderContext() {
		List<Spreadsheet.Cell> cells = reader.read(new ByteArrayInputStream(SUMMARY)).cells();

		Spreadsheet.Cell change = cell(cells, "D5");
		assertThat(change.displayValue()).isEqualTo("12.5%");
		assertThat(change.rawValue()).isEqualTo("0.125");
		assertThat(change.valueType()).isEqualTo(Spreadsheet.ValueType.NUMBER);
		assertThat(change.columnHeader()).isEqualTo("Change");
		assertThat(change.rowLabel()).isEqualTo("Revenue");
		assertThat(change.sheet()).isEqualTo("Summary");
		assertThat(change.rowNumber()).isEqualTo(5);

		Spreadsheet.Cell revenue = cell(cells, "C5");
		assertThat(revenue.displayValue()).isEqualTo("1,350");
		assertThat(revenue.rawValue()).isEqualTo("1350");
		assertThat(revenue.columnHeader()).isEqualTo("FY2026"); // from the merged header region

		Spreadsheet.Cell title = cell(cells, "A1");
		assertThat(title.columnHeader()).isNull();
	}

	@Test
	void datesAreIso() {
		Spreadsheet.Cell date = cell(reader.read(new ByteArrayInputStream(SUMMARY)).cells(), "B6");

		assertThat(date.valueType()).isEqualTo(Spreadsheet.ValueType.DATE);
		assertThat(date.displayValue()).isEqualTo("2026-03-31");
		assertThat(date.rawValue()).isEqualTo("2026-03-31");
	}

	@Test
	void formulaReportsCachedResultAndIsNeverEvaluated() {
		Spreadsheet.Cell formula = cell(reader.read(new ByteArrayInputStream(SUMMARY)).cells(), "C6");

		assertThat(formula.formula()).isTrue();
		assertThat(formula.displayValue()).isEqualTo("999");
		assertThat(formula.rawValue()).isEqualTo("999");
	}

	@Test
	void withoutQualifyingHeaderRowColumnLettersAreUsed() {
		byte[] numbers = xlsx(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Numbers");
			XSSFRow first = sheet.createRow(0);
			first.createCell(0).setCellValue("Only one text cell");
			XSSFRow second = sheet.createRow(1);
			second.createCell(0).setCellValue(1);
			second.createCell(1).setCellValue(2);
		});

		List<ExtractedChunk> chunks = extract(numbers);

		assertThat(reader.read(new ByteArrayInputStream(numbers)).sheets().get(0).headerRowNumber()).isNull();
		// The single-cell row is plain text; the multi-cell row keeps the column-letter fallback.
		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly("Only one text cell", "A: 1 | B: 2");
		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly("Numbers!A1", "Numbers!A2:B2");
	}

	@Test
	void singleCellRowBelowHeaderIsPlainText() {
		byte[] withNote = xlsx(workbook -> {
			XSSFSheet sheet = workbook.createSheet("Costs");
			XSSFRow header = sheet.createRow(0);
			header.createCell(0).setCellValue("Item");
			header.createCell(1).setCellValue("Cost");
			XSSFRow data = sheet.createRow(1);
			data.createCell(0).setCellValue("Rent");
			data.createCell(1).setCellValue(500);
			sheet.createRow(3).createCell(0).setCellValue("Figures exclude VAT.");
		});

		assertThat(extract(withNote)).extracting(ExtractedChunk::text).containsExactly(
				"Item | Cost", "Item: Rent | Cost: 500", "Figures exclude VAT.");
	}

	@Test
	void corruptFileIsReported() {
		assertThatThrownBy(() -> extract("PK\u0003\u0004 not a zip".getBytes(StandardCharsets.ISO_8859_1)))
				.isInstanceOf(DocumentExtractionException.class)
				.hasMessage("The file is corrupt or could not be read.");
	}

	private List<ExtractedChunk> extract(byte[] xlsx) {
		return extractor.extract(new ByteArrayInputStream(xlsx));
	}

	private static Spreadsheet.Cell cell(List<Spreadsheet.Cell> cells, String ref) {
		return cells.stream().filter(c -> c.ref().equals(ref)).findFirst().orElseThrow();
	}

	private static void number(XSSFRow row, int column, double value, CellStyle style) {
		XSSFCell cell = row.createCell(column);
		cell.setCellValue(value);
		cell.setCellStyle(style);
	}

	private static byte[] xlsx(Consumer<XSSFWorkbook> builder) {
		try (XSSFWorkbook workbook = new XSSFWorkbook()) {
			builder.accept(workbook);
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			workbook.write(bytes);
			return bytes.toByteArray();
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
