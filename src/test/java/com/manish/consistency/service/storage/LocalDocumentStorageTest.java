package com.manish.consistency.service.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalDocumentStorageTest {

	/** SHA-256 of the ASCII bytes "hello". */
	private static final String HELLO_SHA256 = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

	@TempDir
	Path directory;

	private LocalDocumentStorage storage;

	@BeforeEach
	void setUp() {
		AppProperties properties = new AppProperties(
				new AppProperties.Storage(directory.toString()),
				new AppProperties.Llm("unused", "model", "model", null, null, Duration.ofSeconds(1), 0, "low", 1000,
						8192, true, new AppProperties.Pricing(null, null)),
				new AppProperties.Web("Europe/London"),
				new AppProperties.Extraction(false, 1, 1), AppProperties.Detection.defaults());
		storage = new LocalDocumentStorage(properties);
	}

	@Test
	void computesSha256AndSize() {
		StoredFile stored = storage.store(stream("hello"));

		assertThat(stored.sha256()).isEqualTo(HELLO_SHA256);
		assertThat(stored.sizeBytes()).isEqualTo(5);
		assertThat(stored.storageKey()).isEqualTo(HELLO_SHA256);
	}

	@Test
	void storesFileUnderItsHashWithSameBytes() throws IOException {
		StoredFile stored = storage.store(stream("hello"));

		Path file = directory.resolve(stored.sha256());
		assertThat(file).exists();
		assertThat(Files.readString(file, StandardCharsets.US_ASCII)).isEqualTo("hello");
	}

	@Test
	void sameContentGivesSameKeyAndLeavesNoTempFiles() throws IOException {
		StoredFile first = storage.store(stream("same content"));
		StoredFile second = storage.store(stream("same content"));

		assertThat(second.storageKey()).isEqualTo(first.storageKey());
		try (Stream<Path> files = Files.list(directory)) {
			assertThat(files).containsExactly(directory.resolve(first.storageKey()));
		}
	}

	@Test
	void doesNotCloseTheCallersStream() {
		TrackingInputStream in = new TrackingInputStream("hello".getBytes(StandardCharsets.US_ASCII));

		storage.store(in);

		assertThat(in.closed).isFalse();
	}

	@Test
	void openReturnsStoredContent() throws IOException {
		StoredFile stored = storage.store(stream("round trip"));

		try (InputStream in = storage.open(stored.storageKey())) {
			assertThat(new String(in.readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("round trip");
		}
	}

	@Test
	void openRejectsKeysThatAreNotHashes() {
		assertThatThrownBy(() -> storage.open("../etc/passwd")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> storage.open(HELLO_SHA256.toUpperCase())).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void openOfMissingFileIsNotFound() {
		assertThatThrownBy(() -> storage.open(HELLO_SHA256)).isInstanceOf(ResourceNotFoundException.class);
	}

	private static InputStream stream(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.US_ASCII));
	}

	private static final class TrackingInputStream extends ByteArrayInputStream {

		private boolean closed;

		TrackingInputStream(byte[] bytes) {
			super(bytes);
		}

		@Override
		public void close() throws IOException {
			closed = true;
			super.close();
		}
	}
}
