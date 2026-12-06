package com.manish.consistency.service.fact;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Consecutive chunks to send to the LLM in one call. In the text each chunk is tagged with its position in the batch
 * (1..n), never its database id, so the same content always gives the same prompt.
 *
 * @param chunkIds   the database ids of the chunks in the batch, in document order; the chunk tagged N is
 *                   {@code chunkIds.get(N - 1)}
 * @param text       the chunks, each wrapped as {@code <chunk id="N" location="…">…</chunk>}
 * @param chunkChars characters of chunk text, excluding the tags
 */
public record LlmBatch(List<Long> chunkIds, String text, int chunkChars) {

	public LlmBatch {
		chunkIds = List.copyOf(chunkIds);
	}

	/** The database id of the chunk tagged {@code localId}. */
	public long chunkId(long localId) {
		if (localId < 1 || localId > chunkIds.size()) {
			throw new IllegalArgumentException("No chunk " + localId + " in a batch of " + chunkIds.size());
		}
		return chunkIds.get((int) localId - 1);
	}

	/** The given chunk texts (by database id) keyed by their tag in this batch, in order. */
	public Map<Long, String> textsByLocalId(Map<Long, String> textByChunkId) {
		Map<Long, String> result = new LinkedHashMap<>();
		for (int i = 0; i < chunkIds.size(); i++) {
			result.put((long) i + 1, textByChunkId.get(chunkIds.get(i)));
		}
		return result;
	}
}
