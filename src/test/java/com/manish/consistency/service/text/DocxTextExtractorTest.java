package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.model.document.LocationType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType;

class DocxTextExtractorTest {

	private final DocxTextExtractor extractor = new DocxTextExtractor();

	@Test
	void paragraphsCarryHeadingPathAndParagraphNumber() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			heading(document, "Heading1", "Fees");
			paragraph(document, "The annual fee is £12,000.");
			heading(document, "Heading2", "Discounts");
			paragraph(document, "A 5% discount applies.");
			heading(document, "Heading1", "Term");
			paragraph(document, "   ");
			paragraph(document, "The term is three years.");
		}));

		assertThat(chunks).extracting(ExtractedChunk::locationType).containsOnly(LocationType.PARAGRAPH);
		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly(
				"Fees · ¶2", "Fees › Discounts · ¶4", "Term · ¶6");
		assertThat(chunks).extracting(ExtractedChunk::heading).containsExactly("Fees", "Fees › Discounts", "Term");
		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly(
				"The annual fee is £12,000.", "A 5% discount applies.", "The term is three years.");
	}

	@Test
	void headingsAreRecognisedByStyleNameAndOutlineLevel() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			XWPFStyles styles = document.createStyles();
			CTStyle style = CTStyle.Factory.newInstance();
			style.setStyleId("Kop1"); // a localised style id; the name is still "heading 1"
			style.setType(STStyleType.PARAGRAPH);
			style.addNewName().setVal("heading 1");
			styles.addStyle(new XWPFStyle(style));
			heading(document, "Kop1", "Overview");
			XWPFParagraph outlined = document.createParagraph();
			outlined.createRun().setText("Background");
			outlined.getCTP().addNewPPr().addNewOutlineLvl().setVal(BigInteger.ONE); // level 2
			paragraph(document, "Some background.");
		}));

		assertThat(chunks).singleElement().satisfies(chunk ->
				assertThat(chunk.locationLabel()).isEqualTo("Overview › Background · ¶3"));
	}

	@Test
	void tableRowsUseHeadersAndResolveMergedCellsByIdentity() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			heading(document, "Heading1", "Results");
			XWPFTable table = document.createTable(3, 4);
			fill(table.getRow(0), "Region", "Metric", "2023", "2024");
			fill(table.getRow(1), "North", "Growth", "1.3", "1.3"); // the same value in two distinct cells
			fill(table.getRow(2), "", "Margin", "1.41", "");
			verticalMerge(table.getRow(1).getCell(0), true);
			verticalMerge(table.getRow(2).getCell(0), false);
			gridSpan(table.getRow(2), 2, 2); // 1.41 spans the 2023 and 2024 columns
		}));

		assertThat(chunks).extracting(ExtractedChunk::locationType).containsOnly(LocationType.TABLE_CELL);
		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly(
				"Results · Table 1 · row 1 (header)", "Results · Table 1 · row 2", "Results · Table 1 · row 3");
		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly(
				"Region | Metric | 2023 | 2024",
				"Region: North | Metric: Growth | 2023: 1.3 | 2024: 1.3",
				"Region: North | Metric: Margin | 2023 / 2024: 1.41");
	}

	@Test
	void headerMergedAcrossColumnsAppliesToEachColumn() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			XWPFTable table = document.createTable(2, 3);
			fill(table.getRow(0), "Item", "FY", "");
			gridSpan(table.getRow(0), 1, 2);
			fill(table.getRow(1), "Revenue", "10", "12");
		}));

		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly(
				"Item | FY", "Item: Revenue | FY: 10 | FY: 12");
	}

	@Test
	void twoColumnTableWithoutHeaderIsKeyValue() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			XWPFTable table = document.createTable(3, 2);
			fill(table.getRow(0), "Company", "Acme Widgets Ltd");
			fill(table.getRow(1), "Year end", "31 March");
			fill(table.getRow(2), "Auditor", "");
		}));

		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly(
				"Table 1 · row 1", "Table 1 · row 2", "Table 1 · row 3");
		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly(
				"Company: Acme Widgets Ltd", "Year end: 31 March", "Auditor");
	}

	@Test
	void twoColumnTableWithBoldFirstRowHasHeader() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			XWPFTable table = document.createTable(2, 2);
			fill(table.getRow(0), "Name", "Role");
			table.getRow(0).getTableCells().forEach(cell ->
					cell.getParagraphs().forEach(p -> p.getRuns().forEach(run -> run.setBold(true))));
			fill(table.getRow(1), "J. Smith", "Director");
		}));

		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly("Name | Role", "Name: J. Smith | Role: Director");
		assertThat(chunks.get(0).locationLabel()).endsWith("(header)");
	}

	@Test
	void twoColumnTableWithRepeatingHeaderRowHasHeader() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			XWPFTable table = document.createTable(2, 2);
			fill(table.getRow(0), "Name", "Role");
			table.getRow(0).setRepeatHeader(true);
			fill(table.getRow(1), "J. Smith", "Director");
		}));

		assertThat(chunks).extracting(ExtractedChunk::text).containsExactly("Name | Role", "Name: J. Smith | Role: Director");
	}

	@Test
	void tablesAreNumberedInBodyOrder() {
		List<ExtractedChunk> chunks = extract(docx(document -> {
			fill(document.createTable(1, 2).getRow(0), "First", "table");
			paragraph(document, "Between the tables.");
			fill(document.createTable(1, 2).getRow(0), "Second", "table");
		}));

		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly(
				"Table 1 · row 1", "¶1", "Table 2 · row 1");
	}

	@Test
	void highlyCompressibleFileIsRefusedAsZipBomb() throws IOException {
		byte[] normal = docx(document -> paragraph(document, "Hello."));
		byte[] bomb = withPaddedDocumentXml(normal, 20_000_000);

		assertThatThrownBy(() -> extract(bomb))
				.isInstanceOf(DocumentExtractionException.class)
				.hasMessage("The file could not be read safely (it may be corrupt or malicious).");
	}

	@Test
	void corruptFileIsReported() {
		assertThatThrownBy(() -> extract("PK\u0003\u0004 not a zip".getBytes(StandardCharsets.ISO_8859_1)))
				.isInstanceOf(DocumentExtractionException.class)
				.hasMessage("The file is corrupt or could not be read.");
	}

	private List<ExtractedChunk> extract(byte[] docx) {
		return extractor.extract(new ByteArrayInputStream(docx));
	}

	private static byte[] docx(Consumer<XWPFDocument> builder) {
		try (XWPFDocument document = new XWPFDocument()) {
			builder.accept(document);
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			document.write(bytes);
			return bytes.toByteArray();
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void heading(XWPFDocument document, String styleId, String text) {
		XWPFParagraph paragraph = document.createParagraph();
		paragraph.setStyle(styleId);
		paragraph.createRun().setText(text);
	}

	private static void paragraph(XWPFDocument document, String text) {
		document.createParagraph().createRun().setText(text);
	}

	private static void fill(XWPFTableRow row, String... values) {
		for (int i = 0; i < values.length; i++) {
			XWPFTableCell cell = row.getCell(i);
			cell.removeParagraph(0);
			cell.addParagraph().createRun().setText(values[i]);
		}
	}

	private static CTTcPr properties(XWPFTableCell cell) {
		return cell.getCTTc().isSetTcPr() ? cell.getCTTc().getTcPr() : cell.getCTTc().addNewTcPr();
	}

	private static void verticalMerge(XWPFTableCell cell, boolean restart) {
		var merge = properties(cell).addNewVMerge();
		if (restart) {
			merge.setVal(STMerge.RESTART);
		}
	}

	/** Makes the cell at {@code index} span {@code span} grid columns, removing the cells it now covers. */
	private static void gridSpan(XWPFTableRow row, int index, int span) {
		properties(row.getCell(index)).addNewGridSpan().setVal(BigInteger.valueOf(span));
		for (int i = 1; i < span; i++) {
			row.removeCell(index + 1);
		}
	}

	/** Copies a DOCX, padding word/document.xml with whitespace so it compresses far beyond POI's safe ratio. */
	private static byte[] withPaddedDocumentXml(byte[] docx, int padding) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(docx));
				ZipOutputStream zip = new ZipOutputStream(out)) {
			for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
				byte[] content = readAll(in);
				zip.putNextEntry(new ZipEntry(entry.getName()));
				if (entry.getName().equals("word/document.xml")) {
					String xml = new String(content, StandardCharsets.UTF_8);
					content = xml.replace("</w:body>", " ".repeat(padding) + "</w:body>")
							.getBytes(StandardCharsets.UTF_8);
				}
				zip.write(content);
				zip.closeEntry();
			}
		}
		return out.toByteArray();
	}

	private static byte[] readAll(InputStream in) throws IOException {
		return in.readAllBytes();
	}
}
