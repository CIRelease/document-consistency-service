package com.manish.consistency.service.text;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.exception.StorageException;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.document.LocationType;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Extracts PDF text page by page with PDFBox. The file is read from a temporary file and PDFBox's scratch
 * buffers are temp-file backed, so a hostile file cannot exhaust memory.
 */
@Component
public class PdfTextExtractor implements DocumentTextExtractor {

	private static final Logger log = LoggerFactory.getLogger(PdfTextExtractor.class);

	@Override
	public FileFormat format() {
		return FileFormat.PDF;
	}

	@Override
	public List<ExtractedChunk> extract(InputStream content) {
		try (TemporaryFile file = TemporaryFile.copyOf(content, ".pdf");
				PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(file.path().toFile()),
						IOUtils.createTempFileOnlyStreamCache())) {
			PDFTextStripper stripper = new PDFTextStripper();
			stripper.setSortByPosition(true);
			int pages = document.getNumberOfPages();
			List<ExtractedChunk> chunks = new ArrayList<>();
			for (int page = 1; page <= pages; page++) {
				stripper.setStartPage(page);
				stripper.setEndPage(page);
				chunks.addAll(ExtractedChunk.fromUnit(LocationType.PAGE, "Page " + page, null, stripper.getText(document)));
			}
			log.debug("PDF: {} pages, {} chunks", pages, chunks.size());
			return chunks;
		}
		catch (InvalidPasswordException ex) {
			throw new DocumentExtractionException("The PDF is password-protected.", ex);
		}
		catch (StorageException ex) {
			throw ex;
		}
		catch (IOException | RuntimeException ex) {
			throw new DocumentExtractionException("The file is corrupt or could not be read.", ex);
		}
	}
}
