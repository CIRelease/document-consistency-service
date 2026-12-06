package com.manish.consistency.service.text;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.manish.consistency.exception.StorageException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

/**
 * Reads every non-blank cell of an XLSX workbook with its displayed value, raw value and header context.
 * <p>
 * Formulas are never evaluated: formula cells report the result cached in the file. Dates are reported as ISO.
 * The header row of a sheet is the first row whose leftmost block of adjacent cells has at least two cells, all
 * text (see {@link #qualifiesAsHeader(List, List)}).
 */
@Component
public class SpreadsheetReader {

	/**
	 * @throws com.manish.consistency.exception.DocumentExtractionException if the file cannot be read
	 */
	public Spreadsheet read(InputStream content) {
		try (TemporaryFile file = TemporaryFile.copyOf(content, ".xlsx")) {
			OPCPackage pkg = OfficeFiles.openReadOnly(file.path().toFile());
			try {
				XSSFWorkbook workbook = new XSSFWorkbook(pkg);
				DataFormatter formatter = new DataFormatter(Locale.UK);
				formatter.setUseCachedValuesForFormulaCells(true);
				List<Spreadsheet.Sheet> sheets = new ArrayList<>();
				for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
					sheets.add(readSheet(workbook.getSheetAt(i), formatter));
				}
				return new Spreadsheet(sheets);
			}
			finally {
				pkg.revert();
			}
		}
		catch (StorageException ex) {
			throw ex;
		}
		catch (IOException | RuntimeException ex) {
			throw OfficeFiles.unreadable(ex);
		}
	}

	private static Spreadsheet.Sheet readSheet(Sheet sheet, DataFormatter formatter) {
		List<RawRow> rawRows = new ArrayList<>();
		for (Row row : sheet) {
			List<RawCell> cells = new ArrayList<>();
			for (Cell cell : row) {
				RawCell raw = readCell(cell, formatter);
				if (raw != null) {
					cells.add(raw);
				}
			}
			if (!cells.isEmpty()) {
				rawRows.add(new RawRow(row.getRowNum() + 1, cells));
			}
		}

		RawRow headerRow = rawRows.stream().filter(SpreadsheetReader::qualifiesAsHeader).findFirst().orElse(null);
		Map<Integer, String> headers = headerRow == null ? Map.of() : headersOf(sheet, headerRow);

		List<Spreadsheet.Row> rows = new ArrayList<>();
		for (RawRow raw : rawRows) {
			String rowLabel = raw.cells().get(0).display();
			List<Spreadsheet.Cell> cells = new ArrayList<>();
			for (RawCell cell : raw.cells()) {
				String columnHeader;
				if (headerRow == null) {
					columnHeader = columnLetter(cell.column());
				}
				else if (raw.rowNumber() <= headerRow.rowNumber()) {
					columnHeader = null;
				}
				else {
					columnHeader = headers.getOrDefault(cell.column(), columnLetter(cell.column()));
				}
				cells.add(new Spreadsheet.Cell(sheet.getSheetName(), cell.ref(), raw.rowNumber(), cell.column(),
						cell.display(), cell.raw(), cell.type(), cell.formula(), columnHeader, rowLabel));
			}
			rows.add(new Spreadsheet.Row(raw.rowNumber(), cells));
		}
		return new Spreadsheet.Sheet(sheet.getSheetName(), headerRow == null ? null : headerRow.rowNumber(), rows);
	}

	/**
	 * The row's leftmost block of adjacent non-blank cells has at least two cells, all of them text (no numbers,
	 * dates, booleans or errors). Cells after a blank column are not judged, so a side note next to the header (e.g.
	 * "Exchange rate | 1.17" beyond an empty column) does not hide it.
	 */
	static boolean qualifiesAsHeader(List<Spreadsheet.ValueType> types, List<Integer> columns) {
		int block = 1;
		while (block < columns.size() && columns.get(block) == columns.get(block - 1) + 1) {
			block++;
		}
		return block >= 2 && types.subList(0, block).stream().allMatch(type -> type == Spreadsheet.ValueType.TEXT);
	}

	private static boolean qualifiesAsHeader(RawRow row) {
		return qualifiesAsHeader(row.cells().stream().map(RawCell::type).toList(),
				row.cells().stream().map(RawCell::column).toList());
	}

	/**
	 * Column index to header text. A header cell merged across several columns applies to every column it covers
	 * (by merged-region identity, not by matching text).
	 */
	private static Map<Integer, String> headersOf(Sheet sheet, RawRow headerRow) {
		Map<Integer, String> headers = new HashMap<>();
		for (RawCell cell : headerRow.cells()) {
			headers.put(cell.column(), cell.display());
		}
		int headerRowIndex = headerRow.rowNumber() - 1;
		for (CellRangeAddress region : sheet.getMergedRegions()) {
			if (region.getFirstRow() == headerRowIndex) {
				String text = headers.get(region.getFirstColumn());
				if (text != null) {
					for (int column = region.getFirstColumn(); column <= region.getLastColumn(); column++) {
						headers.put(column, text);
					}
				}
			}
		}
		return headers;
	}

	/** The cell's values, or {@code null} if it is blank. Formula cells use their cached result. */
	private static RawCell readCell(Cell cell, DataFormatter formatter) {
		CellType type = cell.getCellType();
		boolean formula = type == CellType.FORMULA;
		if (formula) {
			type = cell.getCachedFormulaResultType();
		}
		int column = cell.getColumnIndex();
		String ref = cell.getAddress().formatAsString();
		return switch (type) {
			case STRING -> {
				String text = TextSplitter.normalise(cell.getStringCellValue());
				yield text.isEmpty() ? null : new RawCell(column, ref, text, text, Spreadsheet.ValueType.TEXT, formula);
			}
			case NUMERIC -> {
				if (DateUtil.isCellDateFormatted(cell)) {
					String iso = iso(cell.getLocalDateTimeCellValue());
					yield new RawCell(column, ref, iso, iso, Spreadsheet.ValueType.DATE, formula);
				}
				String raw = BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
				yield new RawCell(column, ref, formatter.formatCellValue(cell), raw, Spreadsheet.ValueType.NUMBER,
						formula);
			}
			case BOOLEAN -> new RawCell(column, ref, formatter.formatCellValue(cell),
					Boolean.toString(cell.getBooleanCellValue()), Spreadsheet.ValueType.BOOLEAN, formula);
			case ERROR -> {
				String error = cell instanceof XSSFCell xssf ? xssf.getErrorCellString() : "#ERROR";
				yield new RawCell(column, ref, error, error, Spreadsheet.ValueType.ERROR, formula);
			}
			default -> null;
		};
	}

	private static String iso(LocalDateTime value) {
		return value.toLocalTime().equals(LocalTime.MIDNIGHT) ? value.toLocalDate().toString() : value.toString();
	}

	private static String columnLetter(int column) {
		return CellReference.convertNumToColString(column);
	}

	private record RawRow(int rowNumber, List<RawCell> cells) {
	}

	private record RawCell(int column, String ref, String display, String raw, Spreadsheet.ValueType type,
			boolean formula) {
	}
}
