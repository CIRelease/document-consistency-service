package com.manish.consistency.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed application settings bound from the {@code consistency.*} properties.
 */
@ConfigurationProperties("consistency")
public record AppProperties(@DefaultValue Storage storage, @DefaultValue Llm llm, @DefaultValue Web web,
		@DefaultValue Extraction extraction, @DefaultValue Detection detection) {

	/**
	 * Conflict detection: candidate lookup, rules and the LLM judge.
	 *
	 * @param minSimilarity            lowest content-word similarity (Dice, 0 to 1) for a candidate pair
	 * @param shortlistPerFact         facts read from the database per distinct set of terms
	 * @param maxCandidatesPerFact     pairs kept per fact after the rules, best first
	 * @param commonTermShare          a term in more than this share of the pool's facts ...
	 * @param commonTermMinFacts       ... and in at least this many facts is ignored as too common
	 * @param documentCommonTermShare  for within-document pairs, a term in more than this share of the document's
	 *                                 facts ...
	 * @param documentCommonTermMinFacts ... and in at least this many of them is ignored too (the document's subject
	 *                                 or its organisation's name, repeated as the entity of many facts)
	 * @param judgeBatchSize           pairs per judge call
	 * @param maxJudgedPairs           pairs sent to the judge per document; the rest are stored as AMBIGUOUS
	 * @param judgeMaxTokens           output token cap (thinking included) per judge call; part of the cache key
	 * @param autoDismissMinConfidence NOT_A_CONFLICT verdicts at or above this confidence are dismissed
	 *                                 automatically; below it they stay open
	 */
	public record Detection(
			@DefaultValue("0.30") double minSimilarity,
			@DefaultValue("50") int shortlistPerFact,
			@DefaultValue("5") int maxCandidatesPerFact,
			@DefaultValue("0.05") double commonTermShare,
			@DefaultValue("50") int commonTermMinFacts,
			@DefaultValue("0.10") double documentCommonTermShare,
			@DefaultValue("5") int documentCommonTermMinFacts,
			@DefaultValue("10") int judgeBatchSize,
			@DefaultValue("300") int maxJudgedPairs,
			@DefaultValue("4096") int judgeMaxTokens,
			@DefaultValue("0.70") double autoDismissMinConfidence) {

		/** The default settings (for tests that build properties by hand). */
		public static Detection defaults() {
			return new Detection(0.30, 50, 5, 0.05, 50, 0.10, 5, 10, 300, 4096, 0.70);
		}
	}

	/**
	 * Background text extraction. With {@code async=false} extraction runs on the calling thread (used in tests).
	 */
	public record Extraction(
			@DefaultValue("true") boolean async,
			@DefaultValue("2") int threads,
			@DefaultValue("100") int queueCapacity) {
	}

	/**
	 * Where uploaded original files are kept.
	 */
	public record Storage(@DefaultValue("./data/files") String directory) {
	}

	/**
	 * Settings for the HTML pages. Timestamps are stored in UTC and shown in this time zone.
	 */
	public record Web(@DefaultValue("Europe/London") String displayTimeZone) {
	}

	/**
	 * LLM settings. The API key is optional so the application can start without it.
	 *
	 * @param mode          {@code live}, {@code cache-only} or {@code disabled}; when unset, live if an API key is set
	 *                      and disabled otherwise (see {@link #effectiveMode()})
	 * @param timeout       per-attempt request timeout
	 * @param maxRetries    retries the SDK makes for 408, 409, 429, 5xx and connection errors
	 * @param effort        output effort sent with every request ({@code low}, {@code medium}, {@code high},
	 *                      {@code xhigh} or {@code max}); part of the cache key
	 * @param batchMaxChars       maximum characters of chunk text per LLM batch
	 * @param extractionMaxTokens output token cap (thinking included) for one fact-extraction batch
	 * @param structuredOutput    send the facts JSON schema as structured output; turn off if the model rejects it
	 * @param pricing             optional prices per million tokens, used only for cost estimates
	 */
	public record Llm(
			@DefaultValue("./llm-cache") String cacheDirectory,
			@DefaultValue("claude-haiku-5-5") String extractionModel,
			@DefaultValue("claude-haiku-5-5") String judgeModel,
			String apiKey,
			LlmMode mode,
			@DefaultValue("120s") Duration timeout,
			@DefaultValue("3") int maxRetries,
			@DefaultValue("low") String effort,
			@DefaultValue("12000") int batchMaxChars,
			@DefaultValue("8192") int extractionMaxTokens,
			@DefaultValue("true") boolean structuredOutput,
			@DefaultValue Pricing pricing) {

		public boolean hasApiKey() {
			return apiKey != null && !apiKey.isBlank();
		}

		/** The configured mode, or live when an API key is set and disabled when not. */
		public LlmMode effectiveMode() {
			if (mode != null) {
				return mode;
			}
			return hasApiKey() ? LlmMode.LIVE : LlmMode.DISABLED;
		}

		@Override
		public String toString() {
			return "Llm[cacheDirectory=" + cacheDirectory + ", extractionModel=" + extractionModel
					+ ", judgeModel=" + judgeModel + ", apiKey=" + (hasApiKey() ? "****" : "<not set>")
					+ ", mode=" + effectiveMode() + ", timeout=" + timeout + ", maxRetries=" + maxRetries
					+ ", effort=" + effort + ", batchMaxChars=" + batchMaxChars + ", extractionMaxTokens="
					+ extractionMaxTokens + ", structuredOutput=" + structuredOutput + ", pricing=" + pricing + "]";
		}
	}

	/**
	 * How the application uses the LLM.
	 */
	public enum LlmMode {
		/** Call the API on a cache miss. */
		LIVE,
		/** Answer only from the cache; a miss is an error. For offline demos. */
		CACHE_ONLY,
		/** Make no LLM calls at all. */
		DISABLED
	}

	/**
	 * Prices in US dollars per million tokens. Either may be unset; costs are shown only when both are set.
	 */
	public record Pricing(Double inputPerMillion, Double outputPerMillion) {

		public boolean isSet() {
			return inputPerMillion != null && outputPerMillion != null;
		}
	}
}
