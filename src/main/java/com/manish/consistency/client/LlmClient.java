package com.manish.consistency.client;

import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmUnavailableException;

/**
 * Sends one prompt to a language model and returns its text reply. All LLM calls in the application go through this
 * interface. The configured bean masks personal data, then answers from the file cache, then calls the API.
 */
public interface LlmClient {

	/**
	 * @throws LlmUnavailableException if LLM calls are disabled, or the mode is cache-only and the request is not cached
	 * @throws LlmCallException        if the call fails, is refused, or the reply is truncated
	 *                                 ({@link com.manish.consistency.exception.LlmTruncatedException}) or empty
	 */
	LlmResponse complete(LlmRequest request);

	/**
	 * Forgets any stored answer to this request, so the next {@link #complete} asks the model again. Callers use it
	 * when a reply turns out to be unusable (for example not valid JSON), so a retry does not get the same bad
	 * answer from the cache. Does nothing for clients without a cache.
	 */
	default void evict(LlmRequest request) {
	}
}
