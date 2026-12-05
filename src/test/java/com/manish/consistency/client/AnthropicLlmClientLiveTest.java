package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * One real call through the full chain (masking, cache, API). Runs only when {@code LLM_LIVE_TEST=true} and
 * {@code ANTHROPIC_API_KEY} are set:
 * <pre>
 * LLM_LIVE_TEST=true ANTHROPIC_API_KEY=... ./gradlew test --tests '*AnthropicLlmClientLiveTest'
 * </pre>
 * Costs a fraction of a cent. The second test checks that the model accepts structured output (a JSON schema).
 */
@EnabledIfEnvironmentVariable(named = "LLM_LIVE_TEST", matches = "true")
class AnthropicLlmClientLiveTest {

	private static final String MODEL = "claude-haiku-5-5";

	@TempDir
	Path cacheDirectory;

	@Test
	void callsTheApiRestoresMaskedValuesAndCachesTheAnswer() {
		String apiKey = System.getenv("ANTHROPIC_API_KEY");
		assertThat(apiKey).as("ANTHROPIC_API_KEY").isNotBlank();
		try (AnthropicLlmClient anthropic = new AnthropicLlmClient(apiKey, Duration.ofSeconds(60), 2)) {
			LlmClient chain = new PersonalDataMaskingLlmClient(new CachingLlmClient(anthropic, cacheDirectory,
					JsonMapper.builder().build(), Clock.systemUTC()));
			LlmRequest request = new LlmRequest(MODEL,
					"Reply with the bracketed placeholder from the user's message and nothing else.",
					"The contact is jane.doe@example.com.", 1024, "live-smoke-v1", "low");

			LlmResponse first = chain.complete(request);
			LlmResponse second = chain.complete(request);

			assertThat(first.cacheHit()).isFalse();
			assertThat(first.inputTokens()).isPositive();
			assertThat(first.outputTokens()).isPositive();
			assertThat(first.text()).contains("jane.doe@example.com");
			assertThat(second.cacheHit()).isTrue();
			assertThat(second.text()).isEqualTo(first.text());
		}
	}

	/**
	 * Confirms the model accepts structured output. If this fails with HTTP 400, set
	 * {@code consistency.llm.structured-output=false}.
	 */
	@Test
	void structuredOutputFollowsTheSchema() {
		String apiKey = System.getenv("ANTHROPIC_API_KEY");
		assertThat(apiKey).as("ANTHROPIC_API_KEY").isNotBlank();
		try (AnthropicLlmClient anthropic = new AnthropicLlmClient(apiKey, Duration.ofSeconds(60), 2)) {
			String schema = "{\"type\":\"object\",\"properties\":{\"colour\":{\"type\":\"string\","
					+ "\"enum\":[\"RED\",\"GREEN\",\"BLUE\"]}},\"required\":[\"colour\"],\"additionalProperties\":false}";
			LlmRequest request = new LlmRequest(MODEL, "Answer in the requested format.",
					"What colour is a clear daytime sky?", 1024, "live-schema-v1", "low", schema);

			LlmResponse response = anthropic.complete(request);

			assertThat(JsonMapper.builder().build().readTree(response.text()).path("colour").asString())
					.isEqualTo("BLUE");
		}
	}
}
