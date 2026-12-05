package com.manish.consistency.config;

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
	 */
	public record Llm(
			@DefaultValue("./llm-cache") String cacheDirectory,
			@DefaultValue("claude-haiku-5-5") String extractionModel,
			@DefaultValue("claude-haiku-5-5") String judgeModel,
			String apiKey) {

		public boolean hasApiKey() {
			return apiKey != null && !apiKey.isBlank();
		}

		@Override
		public String toString() {
			return "Llm[cacheDirectory=" + cacheDirectory + ", extractionModel=" + extractionModel
					+ ", judgeModel=" + judgeModel + ", apiKey=" + (hasApiKey() ? "****" : "<not set>") + "]";
		}
	}
}
