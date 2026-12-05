package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.manish.consistency.exception.LlmUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class CachingLlmClientTest {

	private static final Pattern RAW_EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

	@TempDir
	Path directory;

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final Clock clock = Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC);
	private final AtomicInteger calls = new AtomicInteger();

	private final LlmClient counting = request -> {
		calls.incrementAndGet();
		return new LlmResponse("answer " + calls.get() + " for " + request.userPrompt(), 100, 20, request.model(),
				false);
	};

	@Test
	void missCallsDelegateAndRepeatIsServedFromFile() throws IOException {
		CachingLlmClient client = new CachingLlmClient(counting, directory, jsonMapper, clock);
		LlmRequest request = request("model-a", "v1", "low", 1000);

		LlmResponse first = client.complete(request);
		LlmResponse second = client.complete(request);

		assertThat(calls).hasValue(1);
		assertThat(first.cacheHit()).isFalse();
		assertThat(second.cacheHit()).isTrue();
		assertThat(second.text()).isEqualTo(first.text());
		assertThat(second.inputTokens()).isEqualTo(100);
		assertThat(second.outputTokens()).isEqualTo(20);
		assertThat(second.model()).isEqualTo("model-a");
		assertThat(cacheFiles()).singleElement()
				.satisfies(file -> assertThat(file.getFileName().toString())
						.isEqualTo(CachingLlmClient.key(request) + ".json"));
	}

	@Test
	void anyChangedFieldGivesADifferentKey() {
		LlmRequest base = request("model-a", "v1", "low", 1000);
		List<LlmRequest> variants = List.of(
				request("model-b", "v1", "low", 1000),
				request("model-a", "v2", "low", 1000),
				request("model-a", "v1", "medium", 1000),
				request("model-a", "v1", "low", 2000),
				new LlmRequest("model-a", "other system", "user text", 1000, "v1", "low"),
				new LlmRequest("model-a", "system", "other user text", 1000, "v1", "low"));

		assertThat(variants).extracting(CachingLlmClient::key)
				.doesNotContain(CachingLlmClient.key(base))
				.doesNotHaveDuplicates();
	}

	@Test
	void outputSchemaIsPartOfTheKeyOnlyWhenPresent() throws NoSuchAlgorithmException {
		LlmRequest plain = request("model-a", "v1", "low", 1000);
		LlmRequest withSchema = new LlmRequest("model-a", "system", "user text", 1000, "v1", "low",
				"{\"type\":\"object\"}");
		LlmRequest otherSchema = new LlmRequest("model-a", "system", "user text", 1000, "v1", "low",
				"{\"type\":\"array\"}");

		assertThat(CachingLlmClient.key(plain)).as("requests without a schema keep their old key")
				.isEqualTo(keyBeforeSchemas("model-a", "v1", "low", "1000", "system", "user text"));
		assertThat(CachingLlmClient.key(withSchema)).isNotEqualTo(CachingLlmClient.key(plain));
		assertThat(CachingLlmClient.key(withSchema)).isNotEqualTo(CachingLlmClient.key(otherSchema));
	}

	/** The key as computed before output schemas existed: SHA-256 over length-prefixed fields. */
	private static String keyBeforeSchemas(String... fields) throws NoSuchAlgorithmException {
		StringBuilder material = new StringBuilder();
		for (String field : fields) {
			material.append(field.length()).append(':').append(field).append('\n');
		}
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(material.toString().getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	void evictRemovesTheStoredAnswerSoTheNextCallAsksAgain() throws IOException {
		CachingLlmClient client = new CachingLlmClient(counting, directory, jsonMapper, clock);
		LlmRequest request = request("model-a", "v1", "low", 1000);
		client.complete(request);

		client.evict(request);

		assertThat(cacheFiles()).isEmpty();
		assertThat(client.complete(request).cacheHit()).isFalse();
		assertThat(calls).hasValue(2);
		client.evict(request("model-b", "v1", "low", 1000)); // nothing stored: no error
	}

	@Test
	void evictThroughMaskingRemovesTheFileThatCompleteWrote() throws IOException {
		LlmClient chain = new PersonalDataMaskingLlmClient(new CachingLlmClient(counting, directory, jsonMapper,
				clock));
		LlmRequest request = new LlmRequest("model-a", "system", "Write to jane@example.com.", 1000, "v1", "low");
		chain.complete(request);
		assertThat(cacheFiles()).hasSize(1);

		chain.evict(request);

		assertThat(cacheFiles()).isEmpty();
	}

	@Test
	void differentModelIsNotServedFromCache() {
		CachingLlmClient client = new CachingLlmClient(counting, directory, jsonMapper, clock);

		client.complete(request("model-a", "v1", "low", 1000));
		LlmResponse other = client.complete(request("model-b", "v1", "low", 1000));

		assertThat(calls).hasValue(2);
		assertThat(other.cacheHit()).isFalse();
		assertThat(other.model()).isEqualTo("model-b");
	}

	@Test
	void fieldBoundariesCannotCollide() {
		LlmRequest one = new LlmRequest("m", "ab", "c", 1000, "v1", "low");
		LlmRequest two = new LlmRequest("m", "a", "bc", 1000, "v1", "low");

		assertThat(CachingLlmClient.key(one)).isNotEqualTo(CachingLlmClient.key(two));
	}

	@Test
	void cacheOnlyThrowsOnAMissAndAnswersAHit() {
		LlmRequest request = request("model-a", "v1", "low", 1000);
		new CachingLlmClient(counting, directory, jsonMapper, clock).complete(request);
		CachingLlmClient cacheOnly = new CachingLlmClient(new UnavailableLlmClient("not cached"), directory,
				jsonMapper, clock);

		assertThat(cacheOnly.complete(request).cacheHit()).isTrue();
		assertThatThrownBy(() -> cacheOnly.complete(request("model-a", "v2", "low", 1000)))
				.isInstanceOf(LlmUnavailableException.class)
				.hasMessage("not cached");
	}

	@Test
	void unreadableFileIsTreatedAsAMiss() throws IOException {
		LlmRequest request = request("model-a", "v1", "low", 1000);
		Files.writeString(directory.resolve(CachingLlmClient.key(request) + ".json"), "{not json");
		CachingLlmClient client = new CachingLlmClient(counting, directory, jsonMapper, clock);

		LlmResponse response = client.complete(request);

		assertThat(response.cacheHit()).isFalse();
		assertThat(calls).hasValue(1);
		assertThat(client.complete(request).cacheHit()).isTrue();
	}

	@Test
	void cacheFilesBehindMaskingContainNoRawEmails() throws IOException {
		LlmClient echo = request -> new LlmResponse("Found: " + request.userPrompt(), 10, 5, request.model(), false);
		LlmClient chain = new PersonalDataMaskingLlmClient(new CachingLlmClient(echo, directory, jsonMapper, clock));

		LlmResponse response = chain.complete(new LlmRequest("model-a", "system", "Write to jane@example.com or "
				+ "joe.bloggs@example.org, tel 07700 900123, NI AB 12 34 56 C.", 1000, "v1", "low"));

		assertThat(response.text()).contains("jane@example.com", "joe.bloggs@example.org", "07700 900123",
				"AB 12 34 56 C");
		assertThat(cacheFiles()).singleElement().satisfies(file -> {
			String content = Files.readString(file);
			assertThat(RAW_EMAIL.matcher(content).find()).as("raw email in cache file").isFalse();
			assertThat(content).contains("[EMAIL_1]", "[EMAIL_2]", "[PHONE_1]", "[NINO_1]")
					.doesNotContain("07700", "AB 12 34 56 C");
		});
	}

	private List<Path> cacheFiles() throws IOException {
		try (Stream<Path> files = Files.list(directory)) {
			return files.toList();
		}
	}

	private static LlmRequest request(String model, String promptVersion, String effort, int maxTokens) {
		return new LlmRequest(model, "system", "user text", maxTokens, promptVersion, effort);
	}
}
