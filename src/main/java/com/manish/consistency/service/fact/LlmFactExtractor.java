package com.manish.consistency.service.fact;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.client.LlmResponse;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.FactExtractionException;
import com.manish.consistency.exception.LlmTruncatedException;
import com.manish.consistency.service.fact.FactReplyParser.UnreadableReplyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds facts in a document's prose chunks with the LLM: selects and batches the chunks, sends each batch, and
 * checks each reply in code. A reply that cannot be read at all is evicted from the response cache (otherwise a
 * retry would get the same bad answer back) and asked for once more; if it is still unreadable, extraction fails.
 * A reply cut off at the output-token cap makes the batch split in two, recursively; only a single chunk whose reply
 * is still cut off fails extraction. No database access and no transactions.
 */
class LlmFactExtractor {

	private static final Logger log = LoggerFactory.getLogger(LlmFactExtractor.class);

	static final String UNREADABLE = "The LLM reply could not be read, even after a retry.";
	static final String SINGLE_CHUNK_TRUNCATED = "The LLM reply was truncated at %d output tokens for a single chunk, "
			+ "so the batch cannot be split further.";
	private static final int ATTEMPTS = 2;

	private final LlmClient llmClient;
	private final FactExtractionPrompt prompt;
	private final FactReplyParser replyParser;
	private final LlmChunkSelector chunkSelector;
	private final AppProperties.Llm settings;

	LlmFactExtractor(LlmClient llmClient, FactExtractionPrompt prompt, FactReplyParser replyParser,
			AppProperties.Llm settings) {
		this.llmClient = llmClient;
		this.prompt = prompt;
		this.replyParser = replyParser;
		this.chunkSelector = new LlmChunkSelector(settings.batchMaxChars());
		this.settings = settings;
	}

	/** A checked fact and the model that found it. */
	record LlmFact(ExtractedFact fact, String model) {
	}

	/**
	 * @param batches      batches made by the chunk selector, before any split
	 * @param splits       batches split in two because a reply was truncated
	 * @param inputTokens  input tokens spent now (cache hits cost nothing)
	 * @param outputTokens output tokens spent now
	 */
	record Result(List<LlmFact> facts, int batches, int splits, int dropped, long inputTokens, long outputTokens,
			int cacheHits) {

		Result {
			facts = List.copyOf(facts);
		}
	}

	/**
	 * @param chunks all of the document's chunks in order (spreadsheet chunks are left out by the selector)
	 * @throws FactExtractionException if a reply stays unreadable after the retry, or if the reply for a single
	 *                                 chunk is truncated
	 */
	Result extract(long documentId, List<LlmChunk> chunks) {
		Map<Long, String> textById = new LinkedHashMap<>();
		chunks.forEach(chunk -> textById.put(chunk.id(), chunk.text()));
		List<LlmBatch> batches = chunkSelector.select(chunks).batches();
		Counts counts = new Counts();
		List<LlmFact> facts = new ArrayList<>();
		for (int i = 0; i < batches.size(); i++) {
			extractSplitting(documentId, String.valueOf(i + 1), batches.size(), batches.get(i), textById, counts,
					facts);
		}
		return new Result(facts, batches.size(), counts.splits, counts.dropped, counts.inputTokens,
				counts.outputTokens, counts.cacheHits);
	}

	/**
	 * Sends one batch and adds its facts. If the reply is truncated (too many facts for the output cap), the batch is
	 * split into two halves and each half is sent instead, recursively, down to a single chunk; each half is tagged
	 * from 1 again, so its prompt is the same on every run and the response cache still answers. A truncated reply
	 * is never cached, so there is nothing to evict.
	 *
	 * @param name the batch's number for the logs: "2" for the second batch, "2.1" for its first half, and so on
	 */
	private void extractSplitting(long documentId, String name, int count, LlmBatch batch, Map<Long, String> textById,
			Counts counts, List<LlmFact> facts) {
		Answer answer;
		try {
			// The reply refers to chunks by their tag in the batch (1..n); map each fact back to its chunk.
			answer = extractBatch(documentId, name, count, batch, batch.textsByLocalId(textById), counts);
		}
		catch (LlmTruncatedException ex) {
			if (batch.size() == 1) {
				log.warn("Document {} batch {}/{}: reply truncated at {} output tokens for a single chunk; cannot "
						+ "split further", documentId, name, count, ex.maxTokens());
				throw new FactExtractionException(SINGLE_CHUNK_TRUNCATED.formatted(ex.maxTokens()));
			}
			List<LlmBatch> halves = batch.halves();
			counts.splits++;
			log.debug("Document {} batch {}/{}: reply truncated at {} output tokens; splitting {} chunks into {} and {}",
					documentId, name, count, ex.maxTokens(), batch.size(), halves.get(0).size(), halves.get(1).size());
			extractSplitting(documentId, name + ".1", count, halves.get(0), textById, counts, facts);
			extractSplitting(documentId, name + ".2", count, halves.get(1), textById, counts, facts);
			return;
		}
		answer.parsed().facts().forEach(fact -> facts.add(
				new LlmFact(fact.withChunkId(batch.chunkId(fact.chunkId())), answer.model())));
		counts.dropped += answer.parsed().droppedTotal();
	}

	LlmRequest request(LlmBatch batch) {
		return new LlmRequest(settings.extractionModel(), prompt.systemPrompt(), prompt.userPrompt(batch),
				settings.extractionMaxTokens(), FactExtractionPrompt.VERSION, settings.effort(),
				settings.structuredOutput() ? prompt.schema() : null);
	}

	private Answer extractBatch(long documentId, String number, int count, LlmBatch batch,
			Map<Long, String> batchTexts, Counts counts) {
		LlmRequest request = request(batch);
		for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
			LlmResponse response = llmClient.complete(request);
			counts.add(response);
			try {
				FactReplyParser.Result parsed = replyParser.parse(response.text(), batchTexts);
				log.debug("Document {} batch {}/{}: {} chunks, {} facts returned, {} kept, dropped {}, {} coerced, "
						+ "tokens {}/{}, cacheHit={}", documentId, number, count, batch.chunkIds().size(),
						parsed.returned(), parsed.facts().size(), parsed.dropped(), parsed.coerced(),
						response.inputTokens(), response.outputTokens(), response.cacheHit());
				return new Answer(parsed, response.model());
			}
			catch (UnreadableReplyException ex) {
				log.warn("Document {} batch {}/{}: unreadable LLM reply ({}, {} chars, cacheHit={}) on attempt {} of "
						+ "{}; evicting it from the cache", documentId, number, count, ex.getMessage(),
						response.text().length(), response.cacheHit(), attempt, ATTEMPTS);
				llmClient.evict(request);
			}
		}
		throw new FactExtractionException(UNREADABLE);
	}

	private record Answer(FactReplyParser.Result parsed, String model) {
	}

	private static final class Counts {

		int dropped;
		int splits;
		long inputTokens;
		long outputTokens;
		int cacheHits;

		void add(LlmResponse response) {
			if (response.cacheHit()) {
				cacheHits++;
			}
			else {
				inputTokens += response.inputTokens();
				outputTokens += response.outputTokens();
			}
		}
	}
}
