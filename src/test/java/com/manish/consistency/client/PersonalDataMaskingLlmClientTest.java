package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class PersonalDataMaskingLlmClientTest {

	private final List<LlmRequest> seen = new ArrayList<>();

	@Test
	void delegateSeesOnlyPlaceholdersAndReplyIsRestored() {
		LlmClient delegate = request -> {
			seen.add(request);
			return new LlmResponse("{\"contact\":\"[EMAIL_1]\",\"phone\":\"[PHONE_1]\"}", 120, 30, "model-x", true);
		};
		LlmClient client = new PersonalDataMaskingLlmClient(delegate);

		LlmResponse response = client.complete(request("Extract facts.",
				"<chunk id=\"1\">Email jane@example.com or call 020 7946 0958.</chunk>"));

		assertThat(seen).singleElement().satisfies(sent -> {
			assertThat(sent.userPrompt()).isEqualTo("<chunk id=\"1\">Email [EMAIL_1] or call [PHONE_1].</chunk>");
			assertThat(sent.systemPrompt()).isEqualTo("Extract facts.");
			assertThat(sent.model()).isEqualTo("model-x");
			assertThat(sent.promptVersion()).isEqualTo("v1");
			assertThat(sent.effort()).isEqualTo("low");
		});
		assertThat(response.text()).isEqualTo("{\"contact\":\"jane@example.com\",\"phone\":\"020 7946 0958\"}");
		assertThat(response.inputTokens()).isEqualTo(120);
		assertThat(response.outputTokens()).isEqualTo(30);
		assertThat(response.cacheHit()).isTrue();
	}

	@Test
	void passesRequestsWithoutPersonalDataThroughUnchanged() {
		LlmRequest original = request("Extract facts.", "Revenue was £12.5m in FY2026.");
		LlmClient client = new PersonalDataMaskingLlmClient(request -> {
			seen.add(request);
			return new LlmResponse("[]", 1, 1, "model-x", false);
		});

		assertThat(client.complete(original).text()).isEqualTo("[]");
		assertThat(seen).containsExactly(original);
	}

	@Test
	void evictSendsTheSameMaskedRequestThatCompleteSent() {
		List<LlmRequest> evicted = new ArrayList<>();
		LlmClient delegate = new LlmClient() {
			@Override
			public LlmResponse complete(LlmRequest request) {
				seen.add(request);
				return new LlmResponse("{}", 1, 1, "model-x", false);
			}

			@Override
			public void evict(LlmRequest request) {
				evicted.add(request);
			}
		};
		LlmClient client = new PersonalDataMaskingLlmClient(delegate);
		LlmRequest request = new LlmRequest("model-x", "Extract facts.", "Email jane@example.com.", 1000, "v1", "low",
				"{\"type\":\"object\"}");

		client.complete(request);
		client.evict(request);

		assertThat(evicted).containsExactlyElementsOf(seen);
		assertThat(evicted.get(0).userPrompt()).isEqualTo("Email [EMAIL_1].");
		assertThat(evicted.get(0).outputSchema()).as("masking keeps the schema").isEqualTo("{\"type\":\"object\"}");
	}

	private static LlmRequest request(String system, String user) {
		return new LlmRequest("model-x", system, user, 1000, "v1", "low");
	}
}
