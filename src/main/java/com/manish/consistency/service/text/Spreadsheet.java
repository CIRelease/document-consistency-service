package com.manish.consistency.service.text;

import java.util.List;

/**
 * Structured cell access to a workbook, read by {@link SpreadsheetReader}: every non-blank cell with its displayed
 * and raw value and its header context. Used to build text chunks and, in later steps, to extract spreadsheet facts
 * in code.
 */
public record Spreadsheet(List<Sheet> sheets) {

	/** All non-blank cells of all sheets, in sheet, row and column order. */
	public List<Cell> cells() {
		return sheets.stream().flatMap(sheet -> sheet.rows().stream()).flatMap(row -> row.cells().stream()).toList();
	}

	/**
	 * @param headerRowNumber 1-based number of the header row, or {@code null} if no row qualifies (then column
	 *                        letters serve as headers)
	 * @param rows            non-empty rows in order
	 */
	public record Sheet(String name, Integer headerRowNumber, List<Row> rows) {
	}

	/**
	 * @param rowNumber 1-based, as shown in Excel
	 * @param cells     non-blank cells in column order
	 */
	public record Row(int rowNumber, List<Cell> cells) {
	}

	/**
	 * @param ref          cell reference without the sheet, e.g. {@code C5}
	 * @param columnIndex  0-based
	 * @param displayValue the value as formatted in the workbook (dates as ISO)
	 * @param rawValue     the underlying value: plain decimal for numbers, ISO for dates, {@code true}/{@code false},
	 *                     or the error code
	 * @param formula      whether the value is a formula's cached result (formulas are never evaluated)
	 * @param columnHeader the header for this column; {@code null} in and above the header row
	 * @param rowLabel     the display value of the first non-blank cell in the row
	 */
	public record Cell(String sheet, String ref, int rowNumber, int columnIndex, String displayValue, String rawValue,
			ValueType valueType, boolean formula, String columnHeader, String rowLabel) {
	}

	public enum ValueType {
		TEXT, NUMBER, DATE, BOOLEAN, ERROR
	}
}
