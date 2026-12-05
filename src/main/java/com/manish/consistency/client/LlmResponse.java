package com.manish.consistency.client;

import java.util.Objects;

/**
 * An LLM reply.
 *
 * @param text         the reply text (thinking excluded)
 * @param inputTokens  input tokens billed for the original call
 * @param outputTokens output tokens billed for the original call, thinking included
 * @param model        the model that answered
 * @param cacheHit     true if this answer came from the cache and cost nothing now
 */
public record LlmResponse(String text, long inputTokens, long outputTokens, String model, boolean cacheHit) {

	public LlmResponse {
		Objects.requireNonNull(text, "text");
		Objects.requireNonNull(model, "model");
	}

	public LlmResponse withText(String newText) {
		return new LlmResponse(newText, inputTokens, outputTokens, model, cacheHit);
	}

	public LlmResponse asCacheHit() {
		return new LlmResponse(text, inputTokens, outputTokens, model, true);
	}

	/** Never includes the reply text. */
	@Override
	public String toString() {
		return "LlmResponse[model=" + model + ", inputTokens=" + inputTokens + ", outputTokens=" + outputTokens
				+ ", cacheHit=" + cacheHit + ", textChars=" + text.length() + "]";
	}
}
