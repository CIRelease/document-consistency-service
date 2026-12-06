package com.manish.consistency.service.fact;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.manish.consistency.model.document.LocationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides which text of a document is sent to the LLM, and in which batches.
 * <ol>
 * <li>Spreadsheet chunks are left out; code extracts their facts.</li>
 * <li>A digit-free sentence that repeats within the document is sent only at its first occurrence (see
 * {@link BoilerplateFilter}); chunks with nothing left are dropped.</li>
 * <li>The remaining chunks are packed, in order, into batches of at most {@code batchMaxChars} characters, each chunk
 * tagged with its position in the batch (1..n) and its location label. A chunk longer than the limit gets a batch of
 * its own.</li>
 * </ol>
 * Database ids are never put in the prompt: the same content always gives the same prompt, so the response cache
 * still answers after a database reset or a re-upload. {@link LlmBatch#chunkId(long)} maps a tag back.
 * Pure logic: the stored chunks are never changed.
 */
public class LlmChunkSelector {

	private static final Logger log = LoggerFactory.getLogger(LlmChunkSelector.class);

	/** Opening or closing chunk tags inside document text, which could otherwise end a chunk early. */
	private static final Pattern CHUNK_TAG = Pattern.compile("(?i)<(/?chunk)");
	private static final String SEPARATOR = LlmBatch.SEPARATOR;

	private final int batchMaxChars;

	public LlmChunkSelector(int batchMaxChars) {
		if (batchMaxChars <= 0) {
			throw new IllegalArgumentException("batchMaxChars must be positive");
		}
		this.batchMaxChars = batchMaxChars;
	}

	/** Selects and batches a document's chunks (in document order), with boilerplate removal. */
	public LlmChunkSelection select(List<LlmChunk> chunks) {
		return select(chunks, BoilerplateFilter.forDocument());
	}

	/** Selects and batches a document's chunks without removing boilerplate. */
	public LlmChunkSelection selectKeepingBoilerplate(List<LlmChunk> chunks) {
		return select(chunks, BoilerplateFilter.none());
	}

	private LlmChunkSelection select(List<LlmChunk> chunks, BoilerplateFilter filter) {
		int spreadsheetDropped = 0;
		int sentencesDropped = 0;
		int emptied = 0;
		int charsBefore = 0;
		int charsAfter = 0;
		List<LlmBatch> batches = new ArrayList<>();
		BatchBuilder current = new BatchBuilder();
		for (LlmChunk chunk : chunks) {
			if (chunk.type() == LocationType.SHEET_CELL) {
				spreadsheetDropped++;
				continue;
			}
			charsBefore += chunk.text().length();
			BoilerplateFilter.FilteredText filtered = filter.apply(chunk.text());
			sentencesDropped += filtered.sentencesRemoved();
			if (filtered.text().isBlank()) {
				emptied++;
				continue;
			}
			charsAfter += filtered.text().length();
			String tagged = tag(current.size() + 1, chunk.locationLabel(), filtered.text());
			if (!current.isEmpty() && current.length() + SEPARATOR.length() + tagged.length() > batchMaxChars) {
				batches.add(current.build());
				current = new BatchBuilder();
				tagged = tag(1, chunk.locationLabel(), filtered.text());
			}
			current.add(new LlmBatch.Entry(chunk.id(), chunk.locationLabel(), filtered.text()), tagged.length());
		}
		if (!current.isEmpty()) {
			batches.add(current.build());
		}
		LlmChunkSelection selection = new LlmChunkSelection(batches, chunks.size(), spreadsheetDropped,
				sentencesDropped, emptied, charsBefore, charsAfter);
		log.debug("Chunk selection: {} chunks in, {} spreadsheet chunks dropped, {} boilerplate sentences dropped, "
				+ "{} chunks emptied, {} chunks in {} batches, {} -> {} chars", selection.chunksIn(),
				spreadsheetDropped, sentencesDropped, emptied, selection.chunksSent(), batches.size(), charsBefore,
				charsAfter);
		return selection;
	}

	/**
	 * {@code <chunk id="N" location="…">text</chunk>}, where N is the chunk's position in its batch; the location is
	 * attribute-escaped.
	 */
	static String tag(long id, String locationLabel, String text) {
		String safe = CHUNK_TAG.matcher(text).replaceAll("&lt;$1");
		return "<chunk id=\"" + id + "\" location=\"" + escapeAttribute(locationLabel) + "\">\n" + safe
				+ "\n</chunk>";
	}

	private static String escapeAttribute(String value) {
		return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static final class BatchBuilder {

		private final List<LlmBatch.Entry> entries = new ArrayList<>();
		private int length;

		boolean isEmpty() {
			return entries.isEmpty();
		}

		int size() {
			return entries.size();
		}

		/** The length of the batch text so far, tags and separators included. */
		int length() {
			return length;
		}

		void add(LlmBatch.Entry entry, int taggedLength) {
			if (!entries.isEmpty()) {
				length += SEPARATOR.length();
			}
			entries.add(entry);
			length += taggedLength;
		}

		LlmBatch build() {
			return new LlmBatch(entries);
		}
	}
}
