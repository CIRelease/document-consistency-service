package com.manish.consistency.service.fact;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Consecutive chunks to send to the LLM in one call. In the text each chunk is tagged with its position in the batch
 * (1..n), never its database id, so the same content always gives the same prompt. A batch can be split into two
 * halves, each tagged from 1 again (see {@link #halves()}).
 *
 * @param entries the chunks in the batch, in document order; the chunk tagged N is {@code entries.get(N - 1)}
 */
public record LlmBatch(List<Entry> entries) {

	/** Between two tagged chunks. */
	static final String SEPARATOR = "\n";

	/**
	 * One chunk as it is sent.
	 *
	 * @param chunkId       the chunk's database id (never put in the prompt)
	 * @param locationLabel the chunk's location label
	 * @param text          the text sent, after boilerplate removal
	 */
	public record Entry(long chunkId, String locationLabel, String text) {
	}

	public LlmBatch {
		if (entries.isEmpty()) {
			throw new IllegalArgumentException("A batch needs at least one chunk");
		}
		entries = List.copyOf(entries);
	}

	/** The number of chunks in the batch. */
	public int size() {
		return entries.size();
	}

	/** The database ids of the chunks in the batch, in document order. */
	public List<Long> chunkIds() {
		return entries.stream().map(Entry::chunkId).toList();
	}

	/** The chunks, each wrapped as {@code <chunk id="N" location="…">…</chunk>}, one per line. */
	public String text() {
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < entries.size(); i++) {
			Entry entry = entries.get(i);
			if (i > 0) {
				text.append(SEPARATOR);
			}
			text.append(LlmChunkSelector.tag(i + 1, entry.locationLabel(), entry.text()));
		}
		return text.toString();
	}

	/** Characters of chunk text, excluding the tags. */
	public int chunkChars() {
		return entries.stream().mapToInt(entry -> entry.text().length()).sum();
	}

	/** The database id of the chunk tagged {@code localId}. */
	public long chunkId(long localId) {
		if (localId < 1 || localId > entries.size()) {
			throw new IllegalArgumentException("No chunk " + localId + " in a batch of " + entries.size());
		}
		return entries.get((int) localId - 1).chunkId();
	}

	/** The given chunk texts (by database id) keyed by their tag in this batch, in order. */
	public Map<Long, String> textsByLocalId(Map<Long, String> textByChunkId) {
		Map<Long, String> result = new LinkedHashMap<>();
		for (int i = 0; i < entries.size(); i++) {
			result.put((long) i + 1, textByChunkId.get(entries.get(i).chunkId()));
		}
		return result;
	}

	/**
	 * The first and second half of the chunks (the second half has the extra chunk when the count is odd), each a
	 * batch of its own with tags from 1.
	 *
	 * @throws IllegalStateException if the batch has a single chunk
	 */
	public List<LlmBatch> halves() {
		if (entries.size() < 2) {
			throw new IllegalStateException("A batch of one chunk cannot be split");
		}
		int middle = entries.size() / 2;
		return List.of(new LlmBatch(entries.subList(0, middle)), new LlmBatch(entries.subList(middle, entries.size())));
	}

	@Override
	public String toString() {
		return "LlmBatch[chunkIds=" + entries.stream().map(e -> Long.toString(e.chunkId()))
				.collect(Collectors.joining(",")) + "]";
	}
}
