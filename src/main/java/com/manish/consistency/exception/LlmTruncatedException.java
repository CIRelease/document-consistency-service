package com.manish.consistency.exception;

/**
 * Thrown when the model stopped at the output-token cap, so the reply is incomplete. A caller that can make the
 * request smaller (fewer chunks per extraction batch) may retry; otherwise it is an ordinary failed call. The message
 * never contains prompt or response text.
 */
public class LlmTruncatedException extends LlmCallException {

	private final int maxTokens;

	public LlmTruncatedException(int maxTokens) {
		super("The reply was truncated at " + maxTokens + " output tokens");
		this.maxTokens = maxTokens;
	}

	public int maxTokens() {
		return maxTokens;
	}
}
