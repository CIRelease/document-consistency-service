package com.manish.consistency.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores each LLM reply as one JSON file and answers repeated requests from it.
 * <p>
 * The key is the SHA-256 of every request field (model, prompt version, effort, max tokens, system prompt and user
 * prompt), so changing the model, the prompt or its settings never reuses an old answer. This client sits after the
 * masking decorator, so the files contain placeholders, never raw personal data. Prompts are not stored.
 */
public class CachingLlmClient implements LlmClient {

	private static final Logger log = LoggerFactory.getLogger(CachingLlmClient.class);

	private final LlmClient delegate;
	private final Path directory;
	private final JsonMapper jsonMapper;
	private final Clock clock;

	public CachingLlmClient(LlmClient delegate, Path directory, JsonMapper jsonMapper, Clock clock) {
		this.delegate = delegate;
		this.directory = directory;
		this.jsonMapper = jsonMapper;
		this.clock = clock;
	}

	@Override
	public LlmResponse complete(LlmRequest request) {
		String key = key(request);
		Path file = directory.resolve(key + ".json");
		Optional<LlmResponse> cached = read(file, key);
		if (cached.isPresent()) {
			log.debug("LLM cache hit: key={} model={} promptVersion={}", shortKey(key), request.model(),
					request.promptVersion());
			return cached.get();
		}
		log.debug("LLM cache miss: key={} model={} promptVersion={}", shortKey(key), request.model(),
				request.promptVersion());
		LlmResponse response = delegate.complete(request);
		write(file, key, request, response);
		return response;
	}

	/** Deletes the stored answer to this request, if any, so the next call asks the delegate again. */
	@Override
	public void evict(LlmRequest request) {
		String key = key(request);
		Path file = directory.resolve(key + ".json");
		try {
			boolean deleted = Files.deleteIfExists(file);
			log.debug("LLM cache evict: key={} deleted={}", shortKey(key), deleted);
		}
		catch (IOException ex) {
			log.error("Could not delete LLM cache file {} in {}", file.getFileName(), directory, ex);
		}
		delegate.evict(request);
	}

	/**
	 * Hex SHA-256 over every request field, each length-prefixed so different splits can never collide. The output
	 * schema is added only when present, so requests without one keep the keys they had before schemas existed.
	 */
	static String key(LlmRequest request) {
		StringBuilder material = new StringBuilder();
		for (String field : new String[] { request.model(), request.promptVersion(), request.effort(),
				Integer.toString(request.maxTokens()), request.systemPrompt(), request.userPrompt() }) {
			material.append(field.length()).append(':').append(field).append('\n');
		}
		if (request.hasOutputSchema()) {
			material.append("schema=").append(request.outputSchema().length()).append(':')
					.append(request.outputSchema()).append('\n');
		}
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(material.toString().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is not available", ex);
		}
	}

	private Optional<LlmResponse> read(Path file, String key) {
		if (!Files.isRegularFile(file)) {
			return Optional.empty();
		}
		try {
			CacheEntry entry = jsonMapper.readValue(file.toFile(), CacheEntry.class);
			if (!key.equals(entry.key()) || entry.text() == null || entry.model() == null) {
				log.warn("LLM cache file {} does not match its key; ignoring it", file.getFileName());
				return Optional.empty();
			}
			return Optional.of(new LlmResponse(entry.text(), entry.inputTokens(), entry.outputTokens(),
					entry.model(), true));
		}
		catch (JacksonException ex) {
			// The parser's message can quote file content (model output), so only the type is logged above DEBUG.
			log.warn("LLM cache file {} is unreadable ({}); treating it as a miss", file.getFileName(),
					ex.getClass().getSimpleName());
			log.debug("LLM cache file {} parse failure", file.getFileName(), ex);
			return Optional.empty();
		}
	}

	private void write(Path file, String key, LlmRequest request, LlmResponse response) {
		CacheEntry entry = new CacheEntry(key, response.model(), request.promptVersion(), request.effort(),
				request.maxTokens(), response.text(), response.inputTokens(), response.outputTokens(),
				Instant.now(clock));
		Path temp = null;
		try {
			Files.createDirectories(directory);
			temp = Files.createTempFile(directory, key, ".tmp");
			jsonMapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), entry);
			try {
				Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (AtomicMoveNotSupportedException ex) {
				Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		catch (IOException | JacksonException ex) {
			// The answer is still returned; it will simply be requested again next time.
			log.error("Could not write LLM cache file {} in {}", file.getFileName(), directory, ex);
			deleteQuietly(temp);
		}
	}

	private static void deleteQuietly(Path temp) {
		if (temp == null) {
			return;
		}
		try {
			Files.deleteIfExists(temp);
		}
		catch (IOException ex) {
			log.debug("Could not delete temporary cache file {}", temp, ex);
		}
	}

	private static String shortKey(String key) {
		return key.substring(0, 12);
	}

	/** The stored form of one reply. */
	record CacheEntry(String key, String model, String promptVersion, String effort, int maxTokens, String text,
			long inputTokens, long outputTokens, Instant createdAt) {
	}
}
