package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.client.LlmResponse;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmUnavailableException;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.DetectionMethod;
import com.manish.consistency.service.conflict.JudgeReplyParser.UnreadableReplyException;
import com.manish.consistency.service.conflict.JudgeReplyParser.Verdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the LLM to judge candidate pairs, in batches, and never fails the document: whatever the judge cannot answer
 * becomes AMBIGUOUS for a person.
 * <ul>
 * <li>An unreadable reply is evicted from the response cache and asked for once more; if it is still unreadable,
 * the batch's pairs are AMBIGUOUS.</li>
 * <li>A verdict that is missing or fails the checks in {@link JudgeReplyParser} leaves its pair AMBIGUOUS.</li>
 * <li>After a failed or unavailable call no further calls are made: the remaining pairs are AMBIGUOUS, rather than
 * waiting through one timeout per batch.</li>
 * <li>Pairs beyond the per-document limit are not sent at all, and are AMBIGUOUS too.</li>
 * </ul>
 * No database access and no transactions.
 */
class LlmJudge {

	private static final Logger log = LoggerFactory.getLogger(LlmJudge.class);

	static final String JUDGE_FAILED = "The judge could not assess this pair, so it needs a person to review it.";
	static final String NOT_JUDGED = "Not sent to the judge because the per-document limit of %d pairs was reached, "
			+ "so it needs a person to review it.";
	private static final int ATTEMPTS = 2;

	private final LlmClient llmClient;
	private final ConflictJudgePrompt prompt;
	private final JudgeReplyParser replyParser;
	private final AppProperties.Llm llmSettings;
	private final AppProperties.Detection settings;

	LlmJudge(LlmClient llmClient, ConflictJudgePrompt prompt, JudgeReplyParser replyParser,
			AppProperties.Llm llmSettings, AppProperties.Detection settings) {
		this.llmClient = llmClient;
		this.prompt = prompt;
		this.replyParser = replyParser;
		this.llmSettings = llmSettings;
		this.settings = settings;
	}

	/**
	 * A pair with its proposed category.
	 *
	 * @param confidence    the judge's confidence, or {@code null} when it gave no valid verdict
	 * @param promptVersion prompt version, or {@code null} when the pair was not judged
	 * @param model         the model that answered, or {@code null} when the pair was not judged
	 */
	record JudgedPair(CandidatePair pair, ConflictCategory category, BigDecimal confidence, String rationale,
			DetectionMethod method, String promptVersion, String model) {
	}

	/**
	 * @param judged       pairs with a valid verdict
	 * @param failed       pairs left AMBIGUOUS because the judge failed or gave no valid verdict
	 * @param notJudged    pairs beyond the per-document limit
	 * @param inputTokens  input tokens spent now (cache hits cost nothing)
	 * @param outputTokens output tokens spent now
	 */
	record Result(List<JudgedPair> pairs, int batches, int judged, int failed, int notJudged, long inputTokens,
			long outputTokens, int cacheHits) {

		Result {
			pairs = List.copyOf(pairs);
		}
	}

	/** Judges the pairs in the order given (highest similarity first), up to the per-document limit. */
	Result judge(long documentId, List<CandidatePair> pairs) {
		int limit = Math.min(pairs.size(), settings.maxJudgedPairs());
		List<List<CandidatePair>> batches = new ArrayList<>();
		for (int i = 0; i < limit; i += settings.judgeBatchSize()) {
			batches.add(pairs.subList(i, Math.min(limit, i + settings.judgeBatchSize())));
		}
		Counts counts = new Counts();
		List<JudgedPair> results = new ArrayList<>();
		boolean available = true;
		for (int i = 0; i < batches.size(); i++) {
			List<CandidatePair> batch = batches.get(i);
			if (!available) {
				batch.forEach(pair -> results.add(failed(pair)));
				counts.failed += batch.size();
				continue;
			}
			try {
				results.addAll(judgeBatch(documentId, i + 1, batches.size(), batch, counts));
			}
			catch (LlmUnavailableException | LlmCallException ex) {
				// The client has already logged a failed call with its details.
				log.warn("Document {} judge batch {}/{}: {}; no further judge calls, {} pairs left for review",
						documentId, i + 1, batches.size(), ex.getClass().getSimpleName(), limit - results.size());
				available = false;
				batch.forEach(pair -> results.add(failed(pair)));
				counts.failed += batch.size();
			}
		}
		String notJudged = NOT_JUDGED.formatted(settings.maxJudgedPairs());
		for (CandidatePair pair : pairs.subList(limit, pairs.size())) {
			results.add(new JudgedPair(pair, ConflictCategory.AMBIGUOUS, null, notJudged,
					DetectionMethod.NOT_JUDGED_LIMIT, null, null));
		}
		if (pairs.size() > limit) {
			log.warn("Document {}: {} candidate pairs exceed the judge limit of {}; the rest are left for review",
					documentId, pairs.size(), settings.maxJudgedPairs());
		}
		return new Result(results, batches.size(), counts.judged, counts.failed, pairs.size() - limit,
				counts.inputTokens, counts.outputTokens, counts.cacheHits);
	}

	LlmRequest request(List<CandidatePair> batch) {
		return new LlmRequest(llmSettings.judgeModel(), prompt.systemPrompt(), prompt.userPrompt(batch),
				settings.judgeMaxTokens(), ConflictJudgePrompt.VERSION, llmSettings.effort(),
				llmSettings.structuredOutput() ? prompt.schema() : null);
	}

	private List<JudgedPair> judgeBatch(long documentId, int number, int count, List<CandidatePair> batch,
			Counts counts) {
		Map<Integer, String> evidence = new LinkedHashMap<>();
		for (int i = 0; i < batch.size(); i++) {
			CandidatePair pair = batch.get(i);
			evidence.put(i + 1, ConflictJudgePrompt.evidence(pair.fact()) + "\n"
					+ ConflictJudgePrompt.evidence(pair.other()));
		}
		LlmRequest request = request(batch);
		for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
			LlmResponse response = llmClient.complete(request);
			counts.add(response);
			try {
				JudgeReplyParser.Result parsed = replyParser.parse(response.text(), evidence);
				log.debug("Document {} judge batch {}/{}: {} pairs, {} verdicts returned, {} kept, {} rejected, "
						+ "tokens {}/{}, cacheHit={}", documentId, number, count, batch.size(), parsed.returned(),
						parsed.verdicts().size(), parsed.rejected(), response.inputTokens(), response.outputTokens(),
						response.cacheHit());
				List<JudgedPair> results = new ArrayList<>();
				for (int i = 0; i < batch.size(); i++) {
					Verdict verdict = parsed.verdicts().get(i + 1);
					if (verdict == null) {
						results.add(failed(batch.get(i)));
						counts.failed++;
					}
					else {
						results.add(new JudgedPair(batch.get(i), verdict.category(), verdict.confidence(),
								verdict.rationale(), DetectionMethod.LLM_JUDGE, ConflictJudgePrompt.VERSION,
								response.model()));
						counts.judged++;
					}
				}
				return results;
			}
			catch (UnreadableReplyException ex) {
				log.warn("Document {} judge batch {}/{}: unreadable LLM reply ({}, {} chars, cacheHit={}) on attempt {} "
						+ "of {}; evicting it from the cache", documentId, number, count, ex.getMessage(),
						response.text().length(), response.cacheHit(), attempt, ATTEMPTS);
				llmClient.evict(request);
			}
		}
		counts.failed += batch.size();
		return batch.stream().map(LlmJudge::failed).toList();
	}

	private static JudgedPair failed(CandidatePair pair) {
		return new JudgedPair(pair, ConflictCategory.AMBIGUOUS, null, JUDGE_FAILED, DetectionMethod.JUDGE_FAILED,
				null, null);
	}

	private static final class Counts {

		int judged;
		int failed;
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
