package com.manish.consistency.client;

import com.manish.consistency.exception.LlmUnavailableException;

/**
 * Refuses every call with a fixed message. Used when LLM calls are disabled, and behind the cache in cache-only mode.
 */
public class UnavailableLlmClient implements LlmClient {

	private final String message;

	public UnavailableLlmClient(String message) {
		this.message = message;
	}

	@Override
	public LlmResponse complete(LlmRequest request) {
		throw new LlmUnavailableException(message);
	}
}
