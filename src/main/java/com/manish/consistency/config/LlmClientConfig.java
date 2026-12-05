package com.manish.consistency.config;

import java.nio.file.Path;
import java.time.Clock;

import com.manish.consistency.client.AnthropicLlmClient;
import com.manish.consistency.client.CachingLlmClient;
import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.PersonalDataMaskingLlmClient;
import com.manish.consistency.client.UnavailableLlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the one {@link LlmClient} for the configured mode. The chain is masking, then the cache, then the API, so
 * neither the cache files nor the API ever see raw emails, phone numbers or NI numbers.
 */
@Configuration(proxyBeanMethods = false)
public class LlmClientConfig implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(LlmClientConfig.class);

	static final String DISABLED_MESSAGE = "LLM calls are disabled (consistency.llm.mode is disabled, or no API key "
			+ "is set). Set ANTHROPIC_API_KEY for live calls, or consistency.llm.mode=cache-only to use cached answers.";
	static final String CACHE_ONLY_MESSAGE = "No cached LLM answer for this request and consistency.llm.mode is "
			+ "cache-only. Run once in live mode to fill the cache, or clear the mode to call the API.";

	private AnthropicLlmClient anthropic;

	@Bean
	public LlmClient llmClient(AppProperties properties, JsonMapper jsonMapper, Clock clock) {
		AppProperties.Llm llm = properties.llm();
		AppProperties.LlmMode mode = llm.effectiveMode();
		log.info("LLM mode {}: extraction model {}, judge model {}, effort {}", mode, llm.extractionModel(),
				llm.judgeModel(), llm.effort());
		Path cacheDirectory = Path.of(llm.cacheDirectory());
		return switch (mode) {
			case DISABLED -> new UnavailableLlmClient(DISABLED_MESSAGE);
			case CACHE_ONLY -> new PersonalDataMaskingLlmClient(new CachingLlmClient(
					new UnavailableLlmClient(CACHE_ONLY_MESSAGE), cacheDirectory, jsonMapper, clock));
			case LIVE -> {
				if (!llm.hasApiKey()) {
					throw new IllegalStateException("consistency.llm.mode is live but no API key is set. "
							+ "Set ANTHROPIC_API_KEY, or use consistency.llm.mode=cache-only or disabled.");
				}
				anthropic = new AnthropicLlmClient(llm.apiKey(), llm.timeout(), llm.maxRetries());
				yield new PersonalDataMaskingLlmClient(
						new CachingLlmClient(anthropic, cacheDirectory, jsonMapper, clock));
			}
		};
	}

	@Override
	public void destroy() {
		if (anthropic != null) {
			anthropic.close();
		}
	}
}
