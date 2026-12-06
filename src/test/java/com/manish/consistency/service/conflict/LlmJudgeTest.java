package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmUnavailableException;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.DetectionMethod;
import com.manish.consistency.model.fact.FactValueType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batching, the evict-and-retry path and the fallbacks to AMBIGUOUS, with the fake LLM client. No network.
 */
class LlmJudgeTest {

	private static final String RATIONALE = "Both state the notice period of Example Ltd with different values.";

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final FakeLlmClient llm = new FakeLlmClient();

	@Test
	void pairsAreSentInBatchesAndEveryVerdictIsKept() {
		llm.respondWith(request -> FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE));

		LlmJudge.Result result = judge(10, 300).judge(1, pairs(23));

		assertThat(llm.requests()).extracting(request -> FakeLlmClient.pairIds(request).size())
				.containsExactly(10, 10, 3);
		assertThat(llm.requests()).allSatisfy(request -> {
			assertThat(request.promptVersion()).isEqualTo(ConflictJudgePrompt.VERSION);
			assertThat(request.model()).isEqualTo("judge-model");
			assertThat(request.maxTokens()).isEqualTo(4096);
			assertThat(request.hasOutputSchema()).isTrue();
		});
		assertThat(result.batches()).isEqualTo(3);
		assertThat(result.judged()).isEqualTo(23);
		assertThat(result.failed()).isZero();
		assertThat(result.pairs()).hasSize(23).allSatisfy(pair -> {
			assertThat(pair.category()).isEqualTo(ConflictCategory.CONTRADICTION);
			assertThat(pair.confidence()).isEqualByComparingTo("0.90");
			assertThat(pair.method()).isEqualTo(DetectionMethod.LLM_JUDGE);
			assertThat(pair.promptVersion()).isEqualTo(ConflictJudgePrompt.VERSION);
			assertThat(pair.model()).isEqualTo(FakeLlmClient.MODEL);
		});
		assertThat(result.inputTokens()).isEqualTo(3000);
	}

	@Test
	void unreadableReplyIsEvictedAndRetriedOnce() {
		AtomicInteger calls = new AtomicInteger();
		llm.respondWith(request -> calls.incrementAndGet() == 1 ? "I think they conflict."
				: FakeLlmClient.verdicts(request, "NOT_A_CONFLICT", 0.8, RATIONALE));

		LlmJudge.Result result = judge(10, 300).judge(1, pairs(2));

		assertThat(llm.requests()).hasSize(2);
		assertThat(llm.evictions()).hasSize(1);
		assertThat(result.judged()).isEqualTo(2);
		assertThat(result.pairs()).extracting(LlmJudge.JudgedPair::category)
				.containsOnly(ConflictCategory.NOT_A_CONFLICT);
	}

	@Test
	void replyThatStaysUnreadableLeavesOnlyThatBatchAmbiguous() {
		AtomicInteger calls = new AtomicInteger();
		llm.respondWith(request -> calls.incrementAndGet() <= 2 ? "not json"
				: FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE));

		LlmJudge.Result result = judge(2, 300).judge(1, pairs(4));

		assertThat(llm.requests()).hasSize(3);
		assertThat(llm.evictions()).hasSize(2);
		assertThat(result.failed()).isEqualTo(2);
		assertThat(result.judged()).isEqualTo(2);
		assertThat(result.pairs()).extracting(LlmJudge.JudgedPair::method).containsExactly(
				DetectionMethod.JUDGE_FAILED, DetectionMethod.JUDGE_FAILED, DetectionMethod.LLM_JUDGE,
				DetectionMethod.LLM_JUDGE);
	}

	@Test
	void failedCallLeavesTheRestAmbiguousWithoutFurtherCalls() {
		AtomicInteger calls = new AtomicInteger();
		llm.respondWith(request -> {
			if (calls.incrementAndGet() == 2) {
				throw new LlmCallException("LLM call failed with HTTP status 529");
			}
			return FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE);
		});

		LlmJudge.Result result = judge(2, 300).judge(1, pairs(7));

		assertThat(llm.requests()).hasSize(2);
		assertThat(result.judged()).isEqualTo(2);
		assertThat(result.failed()).isEqualTo(5);
		assertThat(result.pairs()).hasSize(7);
		assertThat(result.pairs().subList(2, 7)).allSatisfy(pair -> {
			assertThat(pair.category()).isEqualTo(ConflictCategory.AMBIGUOUS);
			assertThat(pair.method()).isEqualTo(DetectionMethod.JUDGE_FAILED);
			assertThat(pair.confidence()).isNull();
			assertThat(pair.rationale()).isEqualTo(LlmJudge.JUDGE_FAILED);
		});
	}

	@Test
	void unavailableLlmLeavesEveryPairAmbiguous() {
		llm.respondWith(request -> {
			throw new LlmUnavailableException("LLM calls are disabled");
		});

		LlmJudge.Result result = judge(10, 300).judge(1, pairs(12));

		assertThat(llm.requests()).hasSize(1);
		assertThat(result.failed()).isEqualTo(12);
		assertThat(result.pairs()).extracting(LlmJudge.JudgedPair::category).containsOnly(ConflictCategory.AMBIGUOUS);
	}

	@Test
	void missingOrInvalidVerdictLeavesThatPairAmbiguous() {
		llm.respondWith(request -> "{\"verdicts\":[{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":0.9,"
				+ "\"rationale\":\"" + RATIONALE + "\"},{\"pairId\":2,\"category\":\"CONTRADICTION\",\"confidence\":0.9,"
				+ "\"rationale\":\"They differ by 7 months.\"}]}");

		LlmJudge.Result result = judge(10, 300).judge(1, pairs(3));

		assertThat(result.pairs()).extracting(LlmJudge.JudgedPair::method).containsExactly(DetectionMethod.LLM_JUDGE,
				DetectionMethod.JUDGE_FAILED, DetectionMethod.JUDGE_FAILED);
		assertThat(result.judged()).isEqualTo(1);
		assertThat(result.failed()).isEqualTo(2);
	}

	@Test
	void pairsBeyondTheLimitAreNotSent() {
		llm.respondWith(request -> FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE));

		LlmJudge.Result result = judge(10, 4).judge(1, pairs(6));

		assertThat(llm.requests()).singleElement()
				.satisfies(request -> assertThat(FakeLlmClient.pairIds(request)).hasSize(4));
		assertThat(result.notJudged()).isEqualTo(2);
		assertThat(result.pairs().subList(4, 6)).allSatisfy(pair -> {
			assertThat(pair.category()).isEqualTo(ConflictCategory.AMBIGUOUS);
			assertThat(pair.method()).isEqualTo(DetectionMethod.NOT_JUDGED_LIMIT);
			assertThat(pair.rationale()).contains("limit of 4 pairs");
		});
	}

	@Test
	void noPairsMeansNoCalls() {
		LlmJudge.Result result = judge(10, 300).judge(1, List.of());

		assertThat(llm.requests()).isEmpty();
		assertThat(result.pairs()).isEmpty();
		assertThat(result.batches()).isZero();
	}

	private LlmJudge judge(int batchSize, int maxPairs) {
		AppProperties.Llm llmSettings = new AppProperties.Llm("unused", "extraction-model", "judge-model", null, null,
				Duration.ofSeconds(1), 0, "low", 12000, 8192, true, new AppProperties.Pricing(null, null));
		AppProperties.Detection defaults = AppProperties.Detection.defaults();
		AppProperties.Detection settings = new AppProperties.Detection(defaults.minSimilarity(),
				defaults.shortlistPerFact(), defaults.maxCandidatesPerFact(), defaults.commonTermShare(),
				defaults.commonTermMinFacts(), defaults.documentCommonTermShare(),
				defaults.documentCommonTermMinFacts(), batchSize, maxPairs, defaults.judgeMaxTokens(),
				defaults.autoDismissMinConfidence());
		return new LlmJudge(llm, new ConflictJudgePrompt(jsonMapper), new JudgeReplyParser(jsonMapper), llmSettings,
				settings);
	}

	/** Cross-document notice-period pairs with different values; the numbers in the rationale occur in none. */
	private static List<CandidatePair> pairs(int count) {
		List<CandidatePair> pairs = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			pairs.add(new CandidatePair(
					fact(1 + i, "Example Ltd", "notice period", null, "3 months", FactValueType.DURATION),
					current(1000 + i, "Example Ltd", "notice period", null, "1 month", FactValueType.DURATION),
					ConflictScope.CROSS_DOCUMENT, 1.0));
		}
		return pairs;
	}
}
