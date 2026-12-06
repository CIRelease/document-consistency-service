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
import com.manish.consistency.service.fact.FactReplyParser.UnreadableReplyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds facts in a document's prose chunks with the LLM: selects and batches the chunks, sends each batch, and
 * checks each reply in code. A reply that cannot be read at all is evicted from the response cache (otherwise a
 * retry would get the same bad answer back) and asked for once more; if it is still unreadable, extraction fails.
 * No database access and no transactions.
 */
class LlmFactExtractor {

	private static final Logger log = LoggerFactory.getLogger(LlmFactExtractor.class);

	static final String UNREADABLE = "The LLM reply could not be read, even after a retry.";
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
	 * @param inputTokens  input tokens spent now (cache hits cost nothing)
	 * @param outputTokens output tokens spent now
	 */
	record Result(List<LlmFact> facts, int batches, int dropped, long inputTokens, long outputTokens,
			int cacheHits) {

		Result {
			facts = List.copyOf(facts);
		}
	}

	/**
	 * @param chunks all of the document's chunks in order (spreadsheet chunks are left out by the selector)
	 * @throws FactExtractionException if a reply stays unreadable after the retry
	 */
	Result extract(long documentId, List<LlmChunk> chunks) {
		Map<Long, String> textById = new LinkedHashMap<>();
		chunks.forEach(chunk -> textById.put(chunk.id(), chunk.text()));
		List<LlmBatch> batches = chunkSelector.select(chunks).batches();
		Counts counts = new Counts();
		List<LlmFact> facts = new ArrayList<>();
		for (int i = 0; i < batches.size(); i++) {
			LlmBatch batch = batches.get(i);
			// The reply refers to chunks by their tag in the batch (1..n); map each fact back to its chunk.
			Map<Long, String> batchTexts = batch.textsByLocalId(textById);
			Answer answer = extractBatch(documentId, i + 1, batches.size(), batch, batchTexts, counts);
			answer.parsed().facts().forEach(fact -> facts.add(
					new LlmFact(fact.withChunkId(batch.chunkId(fact.chunkId())), answer.model())));
			counts.dropped += answer.parsed().droppedTotal();
		}
		return new Result(facts, batches.size(), counts.dropped, counts.inputTokens, counts.outputTokens,
				counts.cacheHits);
	}

	LlmRequest request(LlmBatch batch) {
		return new LlmRequest(settings.extractionModel(), prompt.systemPrompt(), prompt.userPrompt(batch),
				settings.extractionMaxTokens(), FactExtractionPrompt.VERSION, settings.effort(),
				settings.structuredOutput() ? prompt.schema() : null);
	}

	private Answer extractBatch(long documentId, int number, int count, LlmBatch batch, Map<Long, String> batchTexts,
			Counts counts) {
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
