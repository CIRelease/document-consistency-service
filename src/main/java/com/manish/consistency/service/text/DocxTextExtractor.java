package com.manish.consistency.service.text;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.manish.consistency.exception.StorageException;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.document.LocationType;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFSDT;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Extracts DOCX body text with POI: one chunk per paragraph (located by heading path and paragraph number) and one
 * per table row (located by table and row number). Headers, footers, footnotes, comments and text boxes are not
 * read in this version.
 */
@Component
public class DocxTextExtractor implements DocumentTextExtractor {

	private static final Logger log = LoggerFactory.getLogger(DocxTextExtractor.class);

	private static final Pattern HEADING_STYLE = Pattern.compile("(?i)heading\\s*(\\d)");
	private static final Pattern TITLE_STYLE = Pattern.compile("(?i)title");
	private static final String PATH_SEPARATOR = " › ";
	private static final String CELL_SEPARATOR = " | ";

	@Override
	public FileFormat format() {
		return FileFormat.DOCX;
	}

	@Override
	public List<ExtractedChunk> extract(InputStream content) {
		try (TemporaryFile file = TemporaryFile.copyOf(content, ".docx")) {
			OPCPackage pkg = OfficeFiles.openReadOnly(file.path().toFile());
			try {
				return new Walker(new XWPFDocument(pkg)).walk();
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

	/** Walks the body in order, keeping the heading path and the paragraph and table counters. */
	private static final class Walker {

		private final XWPFDocument document;
		private final Deque<Heading> headings = new ArrayDeque<>();
		private final List<ExtractedChunk> chunks = new ArrayList<>();
		private int paragraphNumber;
		private int tableNumber;

		Walker(XWPFDocument document) {
			this.document = document;
		}

		List<ExtractedChunk> walk() {
			for (IBodyElement element : document.getBodyElements()) {
				if (element instanceof XWPFParagraph paragraph) {
					paragraph(paragraph.getText(), headingLevel(paragraph));
				}
				else if (element instanceof XWPFTable table) {
					table(table);
				}
				else if (element instanceof XWPFSDT contentControl) {
					paragraph(contentControl.getContent().getText(), null);
				}
			}
			log.debug("DOCX: {} paragraphs, {} tables, {} chunks", paragraphNumber, tableNumber, chunks.size());
			return chunks;
		}

		private void paragraph(String text, Integer headingLevel) {
			if (text == null || text.isBlank()) {
				return;
			}
			paragraphNumber++;
			if (headingLevel != null) {
				while (!headings.isEmpty() && headings.peekLast().level() >= headingLevel) {
					headings.removeLast();
				}
				headings.addLast(new Heading(headingLevel, TextSplitter.normalise(text).replace('\n', ' ')));
				return;
			}
			String path = headingPath();
			chunks.addAll(ExtractedChunk.fromUnit(LocationType.PARAGRAPH,
					ExtractedChunk.labelWithHeading(path, "¶" + paragraphNumber), path, text));
		}

		private void table(XWPFTable table) {
			tableNumber++;
			List<XWPFTableRow> rows = table.getRows();
			List<List<GridCell>> grid = buildGrid(rows);
			if (grid.isEmpty()) {
				return;
			}
			int columns = grid.stream().mapToInt(Walker::width).max().orElse(0);
			boolean hasHeader = rows.get(0).isRepeatHeader() || allBold(rows.get(0)) || columns >= 3;
			String path = headingPath();
			for (int r = 0; r < grid.size(); r++) {
				List<GridCell> row = grid.get(r);
				String location = "Table " + tableNumber + " · row " + (r + 1);
				String text;
				if (hasHeader && r == 0) {
					location += " (header)";
					text = values(row);
				}
				else if (hasHeader) {
					text = withHeaders(row, grid.get(0));
				}
				else if (columns == 2) {
					text = keyValue(row);
				}
				else {
					text = values(row);
				}
				chunks.addAll(ExtractedChunk.fromUnit(LocationType.TABLE_CELL,
						ExtractedChunk.labelWithHeading(path, location), path, text));
			}
		}

		/**
		 * One entry per logical cell, positioned on the table grid. A cell spanning several grid columns appears
		 * once; a vertical-merge continuation points at the cell that started the merge. Cells are identified by
		 * position, never by text, so adjacent cells holding the same value are all kept.
		 */
		private static List<List<GridCell>> buildGrid(List<XWPFTableRow> rows) {
			List<List<GridCell>> grid = new ArrayList<>();
			for (XWPFTableRow row : rows) {
				List<GridCell> previous = grid.isEmpty() ? List.of() : grid.get(grid.size() - 1);
				List<GridCell> cells = new ArrayList<>();
				int column = 0;
				for (XWPFTableCell cell : row.getTableCells()) {
					CTTcPr properties = cell.getCTTc().getTcPr();
					int span = gridSpan(properties);
					GridCell origin = isMergeContinuation(properties) ? startingAt(previous, column) : null;
					cells.add(new GridCell(column, span, cellText(cell), origin));
					column += span;
				}
				grid.add(cells);
			}
			return grid;
		}

		private static int gridSpan(CTTcPr properties) {
			if (properties == null || !properties.isSetGridSpan() || properties.getGridSpan().getVal() == null) {
				return 1;
			}
			return Math.max(1, properties.getGridSpan().getVal().intValue());
		}

		private static boolean isMergeContinuation(CTTcPr properties) {
			return properties != null && properties.isSetVMerge()
					&& properties.getVMerge().getVal() != STMerge.RESTART;
		}

		private static GridCell startingAt(List<GridCell> row, int column) {
			for (GridCell cell : row) {
				if (cell.start() == column) {
					return cell.origin();
				}
			}
			return null;
		}

		private static int width(List<GridCell> row) {
			if (row.isEmpty()) {
				return 0;
			}
			GridCell last = row.get(row.size() - 1);
			return last.start() + last.span();
		}

		private static String cellText(XWPFTableCell cell) {
			return TextSplitter.normalise(cell.getText()).replace('\n', ' ');
		}

		/** True if every run with text in the row is bold (and there is at least one). */
		private static boolean allBold(XWPFTableRow row) {
			boolean anyText = false;
			for (XWPFTableCell cell : row.getTableCells()) {
				for (XWPFParagraph paragraph : cell.getParagraphs()) {
					for (XWPFRun run : paragraph.getRuns()) {
						String text = run.text();
						if (text != null && !text.isBlank()) {
							anyText = true;
							if (!run.isBold()) {
								return false;
							}
						}
					}
				}
			}
			return anyText;
		}

		/** "Header: value | Header: value", headers taken from the header cells covering each cell's columns. */
		private static String withHeaders(List<GridCell> row, List<GridCell> headerRow) {
			List<String> parts = new ArrayList<>();
			for (GridCell cell : row) {
				String value = cell.value();
				if (value.isBlank()) {
					continue;
				}
				String header = headerRow.stream()
						.filter(h -> h.start() < cell.start() + cell.span() && cell.start() < h.start() + h.span())
						.map(GridCell::origin)
						.distinct() // by identity: GridCell does not override equals
						.map(GridCell::value)
						.filter(text -> !text.isBlank())
						.collect(Collectors.joining(" / "));
				parts.add((header.isEmpty() ? "Column " + (cell.start() + 1) : header) + ": " + value);
			}
			return String.join(CELL_SEPARATOR, parts);
		}

		/** A two-column row without a header: "Label: value". */
		private static String keyValue(List<GridCell> row) {
			if (row.size() != 2) {
				return values(row);
			}
			String label = row.get(0).value();
			String value = row.get(1).value();
			if (label.isBlank() || value.isBlank()) {
				return label.isBlank() ? value : label;
			}
			return label + ": " + value;
		}

		private static String values(List<GridCell> row) {
			return row.stream().map(GridCell::value).filter(v -> !v.isBlank())
					.collect(Collectors.joining(CELL_SEPARATOR));
		}

		private String headingPath() {
			if (headings.isEmpty()) {
				return null;
			}
			return headings.stream().map(Heading::text).collect(Collectors.joining(PATH_SEPARATOR));
		}

		/** Heading level from the style name, the style id, or the paragraph's outline level; null for body text. */
		private Integer headingLevel(XWPFParagraph paragraph) {
			String styleId = paragraph.getStyleID();
			if (styleId != null) {
				XWPFStyles styles = document.getStyles();
				XWPFStyle style = styles == null ? null : styles.getStyle(styleId);
				Integer fromName = style == null ? null : levelFromStyle(style.getName());
				if (fromName != null) {
					return fromName;
				}
				Integer fromId = levelFromStyle(styleId);
				if (fromId != null) {
					return fromId;
				}
			}
			CTPPr properties = paragraph.getCTP().getPPr();
			if (properties != null && properties.isSetOutlineLvl() && properties.getOutlineLvl().getVal() != null) {
				int level = properties.getOutlineLvl().getVal().intValue();
				if (level < 9) { // 9 means body text
					return level + 1;
				}
			}
			return null;
		}

		private static Integer levelFromStyle(String name) {
			if (name == null) {
				return null;
			}
			Matcher heading = HEADING_STYLE.matcher(name.strip());
			if (heading.matches()) {
				return Integer.parseInt(heading.group(1));
			}
			return TITLE_STYLE.matcher(name.strip()).matches() ? 0 : null;
		}
	}

	private record Heading(int level, String text) {
	}

	/** A logical table cell: grid position, own text, and the cell that started its vertical merge (or itself). */
	private static final class GridCell {

		private final int start;
		private final int span;
		private final String text;
		private final GridCell origin;

		GridCell(int start, int span, String text, GridCell origin) {
			this.start = start;
			this.span = span;
			this.text = text;
			this.origin = origin == null ? this : origin;
		}

		int start() {
			return start;
		}

		int span() {
			return span;
		}

		GridCell origin() {
			return origin;
		}

		/** The cell's value: its own text, or for a vertical-merge continuation the text of the merge's first cell. */
		String value() {
			return origin.text;
		}
	}
}
