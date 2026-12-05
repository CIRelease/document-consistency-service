package com.manish.consistency.exception;

/**
 * Thrown when no LLM answer can be produced without calling the API: LLM calls are disabled, or the mode is
 * cache-only and the request is not in the cache.
 */
public class LlmUnavailableException extends RuntimeException {

	public LlmUnavailableException(String message) {
		super(message);
	}
}
