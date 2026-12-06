package com.manish.consistency.service.text;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.document.LocationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns each non-empty spreadsheet row into one chunk. No row is dropped: rows above the header (titles, notes) and
 * the header row itself are chunks too. Rows below the header are written "Header: value | Header: value"; a row
 * with a single non-empty cell is written as plain text.
 */
@Component
public class XlsxTextExtractor implements DocumentTextExtractor {

	private static final Logger log = LoggerFactory.getLogger(XlsxTextExtractor.class);

	private static final String CELL_SEPARATOR = " | ";

	private final SpreadsheetReader spreadsheetReader;

	public XlsxTextExtractor(SpreadsheetReader spreadsheetReader) {
		this.spreadsheetReader = spreadsheetReader;
	}

	@Override
	public FileFormat format() {
		return FileFormat.XLSX;
	}

	@Override
	public List<ExtractedChunk> extract(InputStream content) {
		Spreadsheet spreadsheet = spreadsheetReader.read(content);
		List<ExtractedChunk> chunks = new ArrayList<>();
		for (Spreadsheet.Sheet sheet : spreadsheet.sheets()) {
			Integer headerRow = sheet.headerRowNumber();
			for (Spreadsheet.Row row : sheet.rows()) {
				List<Spreadsheet.Cell> cells = row.cells();
				String location = locationOf(sheet, row);
				String text;
				if (cells.size() == 1) {
					// Title and note rows: plain text, no column prefix, wherever they are on the sheet.
					text = cells.get(0).displayValue();
				}
				else if (headerRow != null && row.rowNumber() <= headerRow) {
					text = cells.stream().map(Spreadsheet.Cell::displayValue)
							.collect(Collectors.joining(CELL_SEPARATOR));
				}
				else {
					text = cells.stream().map(XlsxTextExtractor::cellText).collect(Collectors.joining(CELL_SEPARATOR));
				}
				chunks.addAll(ExtractedChunk.fromUnit(LocationType.SHEET_CELL, location, sheet.name(), text));
			}
		}
		log.debug("XLSX: {} sheets, {} chunks", spreadsheet.sheets().size(), chunks.size());
		return chunks;
	}

	/**
	 * The location label of a row's chunk, e.g. {@code Revenue!A5:F5} or {@code Revenue!A1:F1 (header)}, before the
	 * column-length truncation applied when chunks are stored. Spreadsheet facts use it to find their row's chunk.
	 */
	public static String locationOf(Spreadsheet.Sheet sheet, Spreadsheet.Row row) {
		String location = sheet.name() + "!" + range(row.cells());
		boolean header = row.cells().size() > 1 && sheet.headerRowNumber() != null
				&& row.rowNumber() == sheet.headerRowNumber();
		return header ? location + " (header)" : location;
	}

	/** Text of one cell inside a data row's chunk ({@code Header: value}); spreadsheet facts quote it. */
	public static String cellText(Spreadsheet.Cell cell) {
		return cell.columnHeader() + ": " + cell.displayValue();
	}

	private static String range(List<Spreadsheet.Cell> cells) {
		String first = cells.get(0).ref();
		String last = cells.get(cells.size() - 1).ref();
		return first.equals(last) ? first : first + ":" + last;
	}
}
