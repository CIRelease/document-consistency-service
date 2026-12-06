package com.manish.consistency.service.document;

import java.util.Arrays;

import com.manish.consistency.exception.UnsupportedFileTypeException;
import com.manish.consistency.model.document.FileFormat;

/**
 * Decides the format of an upload from both its extension and its leading bytes; both must agree.
 */
public final class FileTypeDetector {

	/** Number of leading bytes callers should supply. */
	public static final int HEADER_LENGTH = 8;

	private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F'};
	private static final byte[] ZIP_MAGIC = {'P', 'K', 0x03, 0x04};

	private static final String SUPPORTED = "Only PDF, DOCX and XLSX files are supported.";

	private FileTypeDetector() {
	}

	/**
	 * @param filename original filename (may be null)
	 * @param header   the first bytes of the file (up to {@link #HEADER_LENGTH})
	 * @throws UnsupportedFileTypeException if the extension is not supported or the content does not match it
	 */
	public static FileFormat detect(String filename, byte[] header) {
		FileFormat format = FileFormat.fromExtension(extensionOf(filename))
				.orElseThrow(() -> new UnsupportedFileTypeException(SUPPORTED));
		byte[] expected = format == FileFormat.PDF ? PDF_MAGIC : ZIP_MAGIC;
		if (!startsWith(header, expected)) {
			throw new UnsupportedFileTypeException("The file's content does not match its ." + format.extension()
					+ " extension. " + SUPPORTED);
		}
		return format;
	}

	private static String extensionOf(String filename) {
		if (filename == null) {
			return null;
		}
		int dot = filename.lastIndexOf('.');
		return dot < 0 || dot == filename.length() - 1 ? null : filename.substring(dot + 1);
	}

	private static boolean startsWith(byte[] data, byte[] prefix) {
		return data != null && data.length >= prefix.length
				&& Arrays.equals(data, 0, prefix.length, prefix, 0, prefix.length);
	}
}
