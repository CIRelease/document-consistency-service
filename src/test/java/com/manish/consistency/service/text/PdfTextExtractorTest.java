package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.model.document.LocationType;
import com.manish.consistency.service.document.TestFiles;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;

class PdfTextExtractorTest {

	private final PdfTextExtractor extractor = new PdfTextExtractor();

	@Test
	void oneChunkPerPageLabelledWithPageNumber() {
		List<ExtractedChunk> chunks = extract(TestFiles.pdfPages("Revenue was 1.2m.", "Headcount was 42."));

		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly("Page 1", "Page 2");
		assertThat(chunks).extracting(ExtractedChunk::locationType).containsOnly(LocationType.PAGE);
		assertThat(chunks.get(0).text()).isEqualTo("Revenue was 1.2m.");
		assertThat(chunks.get(1).text()).isEqualTo("Headcount was 42.");
		assertThat(chunks).extracting(ExtractedChunk::heading).containsOnlyNulls();
	}

	@Test
	void blankPagesAreSkippedButNumberingIsKept() {
		List<ExtractedChunk> chunks = extract(TestFiles.pdfPages("First page.", "", "Third page."));

		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsExactly("Page 1", "Page 3");
	}

	@Test
	void longPageIsSplitIntoSeveralChunksWithTheSameLabel() {
		String page = IntStream.range(0, 60)
				.mapToObj(i -> "Line " + i + " has two sentences in it. And this is the second one here.")
				.collect(Collectors.joining("\n"));

		List<ExtractedChunk> chunks = extract(TestFiles.pdfPages(page));

		assertThat(chunks).hasSizeGreaterThan(1);
		assertThat(chunks).extracting(ExtractedChunk::locationLabel).containsOnly("Page 1");
		assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.text().length())
				.isLessThanOrEqualTo(TextSplitter.MAX_CHUNK_CHARS));
	}

	@Test
	void pdfWithoutTextGivesNoChunks() {
		assertThat(extract(TestFiles.pdfPages("", ""))).isEmpty();
	}

	@Test
	void passwordProtectedPdfIsReported() throws IOException {
		byte[] encrypted;
		try (PDDocument document = Loader.loadPDF(TestFiles.pdf("secret"))) {
			StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-pw", "user-pw",
					new AccessPermission());
			document.protect(policy);
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			document.save(bytes);
			encrypted = bytes.toByteArray();
		}

		assertThatThrownBy(() -> extract(encrypted))
				.isInstanceOf(DocumentExtractionException.class)
				.hasMessage("The PDF is password-protected.");
	}

	@Test
	void corruptPdfIsReported() {
		byte[] corrupt = "%PDF-1.4\nthis is not really a PDF".getBytes(StandardCharsets.US_ASCII);

		assertThatThrownBy(() -> extract(corrupt))
				.isInstanceOf(DocumentExtractionException.class)
				.hasMessage("The file is corrupt or could not be read.");
	}

	private List<ExtractedChunk> extract(byte[] pdf) {
		return extractor.extract(new ByteArrayInputStream(pdf));
	}
}
