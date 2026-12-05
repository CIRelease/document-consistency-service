package com.manish.consistency.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed application settings bound from the {@code consistency.*} properties.
 */
@ConfigurationProperties("consistency")
public record AppProperties(@DefaultValue Storage storage, @DefaultValue Llm llm, @DefaultValue Web web,
		@DefaultValue Extraction extraction) {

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
