package com.manish.consistency.service;

import java.util.List;

/**
 * Consecutive chunks to send to the LLM in one call.
 *
 * @param chunkIds   the ids of the chunks in the batch, in document order
 * @param text       the chunks, each wrapped as {@code <chunk id="N" location="…">…</chunk>}
 * @param chunkChars characters of chunk text, excluding the tags
 */
public record LlmBatch(List<Long> chunkIds, String text, int chunkChars) {

	public LlmBatch {
		chunkIds = List.copyOf(chunkIds);
	}
}
