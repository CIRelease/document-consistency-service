package com.manish.consistency.model.document;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Supported upload formats.
 */
public enum FileFormat {
	PDF("pdf"),
	DOCX("docx"),
	XLSX("xlsx");

	private final String extension;

	FileFormat(String extension) {
		this.extension = extension;
	}

	public String extension() {
		return extension;
	}

	/** The format whose extension matches, ignoring case. */
	public static Optional<FileFormat> fromExtension(String extension) {
		if (extension == null) {
			return Optional.empty();
		}
		String lower = extension.toLowerCase(Locale.ROOT);
		return Arrays.stream(values()).filter(f -> f.extension.equals(lower)).findFirst();
	}
}
