package com.manish.consistency.service.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * Points {@code consistency.storage.directory} at a fresh temporary directory, so tests never write to
 * {@code ./data/files}. The directory is deleted when the JVM exits.
 */
public class TempStorageDirectoryInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		Path directory;
		try {
			directory = Files.createTempDirectory("consistency-test-files-");
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteRecursively(directory)));
		context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("tempStorageDirectory",
				Map.of("consistency.storage.directory", directory.toString())));
	}

	private static void deleteRecursively(Path directory) {
		try (Stream<Path> paths = Files.walk(directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		}
		catch (IOException ignored) {
			// Best effort: it is a temporary directory.
		}
	}
}
