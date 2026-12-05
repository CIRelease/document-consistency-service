package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;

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
		assertThat(params.outputConfig()).hasValueSatisfying(config ->
				assertThat(config.effort()).hasValue(OutputConfig.Effort.LOW));
	}
}
