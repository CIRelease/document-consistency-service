package com.manish.consistency.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.manish.consistency.exception.UnsupportedFileTypeException;
import com.manish.consistency.model.FileFormat;
import com.manish.consistency.support.TestFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class FileTypeDetectorTest {

	private static final byte[] PDF = TestFiles.pdf("x");
	private static final byte[] ZIP = TestFiles.zip("x");

	@Test
	void detectsEachSupportedFormat() {
		assertThat(FileTypeDetector.detect("report.pdf", PDF)).isEqualTo(FileFormat.PDF);
		assertThat(FileTypeDetector.detect("letter.docx", ZIP)).isEqualTo(FileFormat.DOCX);
		assertThat(FileTypeDetector.detect("figures.xlsx", ZIP)).isEqualTo(FileFormat.XLSX);
	}

	@Test
	void extensionIsCaseInsensitive() {
		assertThat(FileTypeDetector.detect("REPORT.PDF", PDF)).isEqualTo(FileFormat.PDF);
		assertThat(FileTypeDetector.detect("Figures.XlSx", ZIP)).isEqualTo(FileFormat.XLSX);
	}

	@ParameterizedTest
	@ValueSource(strings = {"notes.txt", "report.pdf.exe", "archive.zip", "report", "report.", "legacy.doc"})
	void unsupportedExtensionIsRejected(String filename) {
		assertThatThrownBy(() -> FileTypeDetector.detect(filename, PDF))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingFilenameIsRejected(String filename) {
		assertThatThrownBy(() -> FileTypeDetector.detect(filename, PDF))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}

	@Test
	void contentThatDoesNotMatchExtensionIsRejected() {
		assertThatThrownBy(() -> FileTypeDetector.detect("report.pdf", ZIP))
				.isInstanceOf(UnsupportedFileTypeException.class)
				.hasMessageContaining(".pdf");
		assertThatThrownBy(() -> FileTypeDetector.detect("letter.docx", PDF))
				.isInstanceOf(UnsupportedFileTypeException.class);
		assertThatThrownBy(() -> FileTypeDetector.detect("figures.xlsx", "plain text".getBytes()))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}

	@Test
	void headerShorterThanSignatureIsRejected() {
		assertThatThrownBy(() -> FileTypeDetector.detect("report.pdf", new byte[] {'%', 'P'}))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}
}
