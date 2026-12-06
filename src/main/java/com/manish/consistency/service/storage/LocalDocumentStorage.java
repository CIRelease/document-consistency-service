package com.manish.consistency.service.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.exception.StorageException;
import org.springframework.stereotype.Component;

/**
 * Content-addressed storage on the local filesystem: each file is kept as {@code <directory>/<sha256>}.
 * Identical content is stored once and shared, so stored files are never deleted.
 */
@Component
public class LocalDocumentStorage implements DocumentStorage {

	private static final Pattern STORAGE_KEY = Pattern.compile("[0-9a-f]{64}");

	private final Path directory;

	public LocalDocumentStorage(AppProperties properties) {
		this.directory = Path.of(properties.storage().directory()).toAbsolutePath().normalize();
	}

	@Override
	public StoredFile store(InputStream content) {
		Path temp = null;
		try {
			Files.createDirectories(directory);
			// Same directory as the target, so the final move is a rename on one filesystem.
			temp = Files.createTempFile(directory, "upload-", ".tmp");
			MessageDigest digest = sha256();
			// Not in try-with-resources: closing it would close the caller's stream.
			DigestInputStream in = new DigestInputStream(content, digest);
			long size;
			try (OutputStream out = Files.newOutputStream(temp)) {
				size = in.transferTo(out);
			}
			String sha256 = HexFormat.of().formatHex(digest.digest());
			Path target = directory.resolve(sha256);
			if (!Files.exists(target)) {
				moveIntoPlace(temp, target);
			}
			return new StoredFile(sha256, sha256, size);
		}
		catch (IOException ex) {
			throw new StorageException("Could not store uploaded file", ex);
		}
		finally {
			deleteQuietly(temp);
		}
	}

	@Override
	public InputStream open(String storageKey) {
		if (storageKey == null || !STORAGE_KEY.matcher(storageKey).matches()) {
			throw new IllegalArgumentException("Invalid storage key");
		}
		try {
			return Files.newInputStream(directory.resolve(storageKey));
		}
		catch (NoSuchFileException ex) {
			throw new ResourceNotFoundException("The stored file could not be found.");
		}
		catch (IOException ex) {
			throw new StorageException("Could not open stored file", ex);
		}
	}

	private static void moveIntoPlace(Path temp, Path target) throws IOException {
		try {
			Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (FileAlreadyExistsException ex) {
			// Another upload of the same content won the race; the content is identical.
		}
		catch (AtomicMoveNotSupportedException ex) {
			try {
				Files.move(temp, target);
			}
			catch (FileAlreadyExistsException ignored) {
				// As above: identical content already in place.
			}
		}
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is not available", ex);
		}
	}

	private static void deleteQuietly(Path path) {
		if (path == null) {
			return;
		}
		try {
			Files.deleteIfExists(path);
		}
		catch (IOException ignored) {
			// A leftover temp file is harmless.
		}
	}
}
