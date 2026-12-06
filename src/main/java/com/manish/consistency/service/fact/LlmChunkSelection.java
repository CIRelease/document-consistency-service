package com.manish.consistency.service.fact;

import java.util.List;

/**
 * What chunk selection will send to the LLM for one document, and what it left out.
 *
 * @param batches                     the batches to send, in document order
 * @param chunksIn                    all chunks of the document
 * @param spreadsheetChunksDropped    spreadsheet chunks left out (their facts are extracted by code)
 * @param boilerplateSentencesDropped repeated digit-free sentences removed from the text sent
 * @param chunksEmptied               chunks left out because only repeated sentences remained
 * @param charsBefore                 characters of the non-spreadsheet chunks as stored
 * @param charsAfter                  characters of chunk text actually sent, excluding tags
 */
public record LlmChunkSelection(List<LlmBatch> batches, int chunksIn, int spreadsheetChunksDropped,
		int boilerplateSentencesDropped, int chunksEmptied, int charsBefore, int charsAfter) {

	public LlmChunkSelection {
		batches = List.copyOf(batches);
	}

	/** Characters of all batch texts, tags included. */
	public int batchChars() {
		return batches.stream().mapToInt(batch -> batch.text().length()).sum();
	}

	/** Chunks that will be sent. */
	public int chunksSent() {
		return batches.stream().mapToInt(batch -> batch.chunkIds().size()).sum();
	}
}
