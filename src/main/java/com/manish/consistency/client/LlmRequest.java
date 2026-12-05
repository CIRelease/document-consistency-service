package com.manish.consistency.client;

import java.util.Objects;
import java.util.Set;

/**
 * One LLM call. Every field is part of the cache key, so changing any of them never reuses an old answer.
 *
 * @param model         model id, e.g. {@code claude-haiku-5-5}
 * @param systemPrompt  fixed instructions
 * @param userPrompt    the content to work on, with document text inside delimited blocks
 * @param maxTokens     cap on output tokens, thinking included
 * @param promptVersion version of the prompt template, bumped whenever its wording changes
 * @param effort        {@code low}, {@code medium}, {@code high}, {@code xhigh} or {@code max}
 * @param outputSchema  JSON schema the reply must follow (structured output), or {@code null} for free text
 */
public record LlmRequest(String model, String systemPrompt, String userPrompt, int maxTokens, String promptVersion,
		String effort, String outputSchema) {

	public static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");

	public LlmRequest {
		requireText(model, "model");
		Objects.requireNonNull(systemPrompt, "systemPrompt");
		requireText(userPrompt, "userPrompt");
		requireText(promptVersion, "promptVersion");
		if (maxTokens <= 0) {
			throw new IllegalArgumentException("maxTokens must be positive");
		}
		if (!EFFORTS.contains(effort)) {
			throw new IllegalArgumentException("effort must be one of " + EFFORTS + " but was " + effort);
		}
		if (outputSchema != null && outputSchema.isBlank()) {
			throw new IllegalArgumentException("outputSchema must be null or a JSON schema");
		}
	}

	/** A request without an output schema (free-text reply). */
	public LlmRequest(String model, String systemPrompt, String userPrompt, int maxTokens, String promptVersion,
			String effort) {
		this(model, systemPrompt, userPrompt, maxTokens, promptVersion, effort, null);
	}

	/** The same request with different prompts; used by the masking decorator. */
	public LlmRequest withPrompts(String newSystemPrompt, String newUserPrompt) {
		return new LlmRequest(model, newSystemPrompt, newUserPrompt, maxTokens, promptVersion, effort, outputSchema);
	}

	public boolean hasOutputSchema() {
		return outputSchema != null;
	}

	/** Never includes the prompts, which may contain document text. */
	@Override
	public String toString() {
		return "LlmRequest[model=" + model + ", promptVersion=" + promptVersion + ", maxTokens=" + maxTokens
				+ ", effort=" + effort + ", schema=" + (hasOutputSchema() ? "yes" : "no") + ", systemChars="
				+ systemPrompt.length() + ", userChars=" + userPrompt.length() + "]";
	}

	private static void requireText(String value, String name) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(name + " must not be blank");
		}
	}
}
