package com.manish.consistency.service.text;

import java.io.File;
import java.io.IOException;

import com.manish.consistency.exception.DocumentExtractionException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;

/**
 * Opening DOCX and XLSX packages read-only from disk.
 * <p>
 * POI's zip-bomb protection ({@code ZipSecureFile}: minimum inflate ratio, maximum entry size) is deliberately left
 * at its defaults; nothing in this application changes it.
 */
final class OfficeFiles {

	private OfficeFiles() {
	}

	/** Opens a package read-only. Callers must {@link OPCPackage#revert()} it when done, which never writes. */
	static OPCPackage openReadOnly(File file) throws IOException {
		try {
			return OPCPackage.open(file, PackageAccess.READ);
		}
		catch (InvalidFormatException ex) {
			throw new IOException(ex);
		}
	}

	/** The analyst-facing reason for a package that could not be read. */
	static DocumentExtractionException unreadable(Exception ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			String message = cause.getMessage();
			if (message != null && message.toLowerCase().contains("zip bomb")) {
				return new DocumentExtractionException(
						"The file could not be read safely (it may be corrupt or malicious).", ex);
			}
		}
		return new DocumentExtractionException("The file is corrupt or could not be read.", ex);
	}
}
