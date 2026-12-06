package com.manish.consistency.model.document;

/**
 * What a chunk's location refers to.
 */
public enum LocationType {
	/** A PDF page. */
	PAGE,
	/** A DOCX body paragraph. */
	PARAGRAPH,
	/** A row of a DOCX table. */
	TABLE_CELL,
	/** A row of cells in a spreadsheet. */
	SHEET_CELL
}
