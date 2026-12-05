package com.manish.consistency.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.manish.consistency.model.FileFormat;
import com.manish.consistency.model.LocationType;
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
				String location = sheet.name() + "!" + range(cells);
				String text;
				if (cells.size() == 1) {
					// Title and note rows: plain text, no column prefix, wherever they are on the sheet.
					text = cells.get(0).displayValue();
				}
				else if (headerRow != null && row.rowNumber() <= headerRow) {
					if (row.rowNumber() == headerRow) {
						location += " (header)";
					}
					text = cells.stream().map(Spreadsheet.Cell::displayValue)
							.collect(Collectors.joining(CELL_SEPARATOR));
				}
				else {
					text = cells.stream().map(cell -> cell.columnHeader() + ": " + cell.displayValue())
							.collect(Collectors.joining(CELL_SEPARATOR));
				}
				chunks.addAll(ExtractedChunk.fromUnit(LocationType.SHEET_CELL, location, sheet.name(), text));
			}
		}
		log.debug("XLSX: {} sheets, {} chunks", spreadsheet.sheets().size(), chunks.size());
		return chunks;
	}

	private static String range(List<Spreadsheet.Cell> cells) {
		String first = cells.get(0).ref();
		String last = cells.get(cells.size() - 1).ref();
		return first.equals(last) ? first : first + ":" + last;
	}
}
