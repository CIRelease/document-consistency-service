package com.manish.consistency.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Small generated files for upload tests. Each call with a different marker gives different content, so tests do
 * not collide on the content hash in the shared test schema.
 */
public final class TestFiles {

	private TestFiles() {
	}

	/** A unique marker for one test's content. */
	public static String unique() {
		return UUID.randomUUID().toString();
	}

	/** Bytes that start with the PDF signature. Not a renderable PDF, just enough for type detection. */
	public static byte[] pdf(String marker) {
		return ("%PDF-1.4\n% " + marker + "\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
	}

	/** A real, minimal ZIP archive (the container format of DOCX and XLSX). */
	public static byte[] zip(String marker) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
			zip.write(("<Types><!-- " + marker + " --></Types>").getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		return bytes.toByteArray();
	}
}
