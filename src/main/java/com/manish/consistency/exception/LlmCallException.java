package com.manish.consistency.exception;

/**
 * Thrown when an LLM call fails: an API error after the SDK's retries, a refusal, or a truncated or empty reply.
 * The message never contains prompt or response text.
 */
public class LlmCallException extends RuntimeException {

	public LlmCallException(String message) {
		super(message);
	}

	public LlmCallException(String message, Throwable cause) {
		super(message, cause);
	}
}
