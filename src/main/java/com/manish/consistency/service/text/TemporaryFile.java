package com.manish.consistency.service.text;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.manish.consistency.exception.StorageException;

/**
 * A copy of a stream in a temporary file, deleted on {@link #close()}. Lets parsers read from disk instead of
 * holding the whole file in memory.
 */
public final class TemporaryFile implements AutoCloseable {

	private final Path path;

	private TemporaryFile(Path path) {
		this.path = path;
	}

	/** Copies the stream (without closing it) into a new temporary file. */
	public static TemporaryFile copyOf(InputStream content, String suffix) {
		Path path = null;
		try {
			path = Files.createTempFile("extract-", suffix);
			try (OutputStream out = Files.newOutputStream(path)) {
				content.transferTo(out);
			}
			return new TemporaryFile(path);
		}
		catch (IOException ex) {
			deleteQuietly(path);
			throw new StorageException("Could not copy document to a temporary file", ex);
		}
	}

	public Path path() {
		return path;
	}

	@Override
	public void close() {
		deleteQuietly(path);
	}

	private static void deleteQuietly(Path path) {
		if (path == null) {
			return;
		}
		try {
			Files.deleteIfExists(path);
		}
		catch (IOException ignored) {
			// A leftover temporary file is harmless.
		}
	}
}
