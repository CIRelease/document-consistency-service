package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import org.junit.jupiter.api.Test;

/**
 * Checks request building only; no network.
 */
class AnthropicLlmClientTest {

	@Test
	void buildsParamsFromTheRequest() {
		LlmRequest request = new LlmRequest("claude-haiku-5-5", "You extract facts.", "<chunk id=\"1\">x</chunk>",
				4000, "extract-v1", "low");

		MessageCreateParams params = AnthropicLlmClient.toParams(request);

		assertThat(params.model().asString()).isEqualTo("claude-haiku-5-5");
		assertThat(params.maxTokens()).isEqualTo(4000);
		assertThat(params.system()).hasValueSatisfying(system ->
				assertThat(system.string()).hasValue("You extract facts."));
		assertThat(params.messages()).singleElement().satisfies(message -> {
			assertThat(message.isUser()).isTrue();
			assertThat(message.content().string()).hasValue("<chunk id=\"1\">x</chunk>");
		});
		assertThat(params.outputConfig()).hasValueSatisfying(config -> {
			assertThat(config.effort()).hasValue(OutputConfig.Effort.LOW);
			assertThat(config.format()).as("no schema, no structured output").isEmpty();
		});
	}

	@Test
	void sendsTheOutputSchemaAsStructuredOutput() {
		String schema = "{\"type\":\"object\",\"properties\":{\"facts\":{\"type\":\"array\"}},"
				+ "\"required\":[\"facts\"],\"additionalProperties\":false}";
		LlmRequest request = new LlmRequest("claude-haiku-5-5", "system", "user", 4000, "extract-v1", "low", schema);

		MessageCreateParams params = AnthropicLlmClient.toParams(request);

		assertThat(params.outputConfig()).hasValueSatisfying(config -> {
			assertThat(config.effort()).hasValue(OutputConfig.Effort.LOW);
			assertThat(config.format()).hasValueSatisfying(format -> {
				Map<String, JsonValue> sent = format.schema()._additionalProperties();
				assertThat(sent).containsOnlyKeys("type", "properties", "required", "additionalProperties");
				assertThat(sent.get("type")).isEqualTo(JsonValue.from("object"));
				assertThat(sent.get("additionalProperties")).isEqualTo(JsonValue.from(false));
				assertThat(sent.get("required")).isEqualTo(JsonValue.from(List.of("facts")));
			});
		});
	}
}
