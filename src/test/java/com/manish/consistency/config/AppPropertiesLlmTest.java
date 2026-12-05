package com.manish.consistency.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import com.manish.consistency.config.AppProperties.LlmMode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class AppPropertiesLlmTest {

	@Test
	void disabledWithoutAKey() {
		assertThat(llm(null, null).effectiveMode()).isEqualTo(LlmMode.DISABLED);
		assertThat(llm("  ", null).effectiveMode()).isEqualTo(LlmMode.DISABLED);
	}

	@Test
	void liveWithAKey() {
		assertThat(llm("sk-test", null).effectiveMode()).isEqualTo(LlmMode.LIVE);
	}

	@Test
	void explicitModeWins() {
		assertThat(llm("sk-test", LlmMode.CACHE_ONLY).effectiveMode()).isEqualTo(LlmMode.CACHE_ONLY);
		assertThat(llm(null, LlmMode.CACHE_ONLY).effectiveMode()).isEqualTo(LlmMode.CACHE_ONLY);
		assertThat(llm("sk-test", LlmMode.DISABLED).effectiveMode()).isEqualTo(LlmMode.DISABLED);
	}

	@Test
	void bindsKebabCaseModeAndDefaults() {
		Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
				"consistency.llm.mode", "cache-only",
				"consistency.llm.pricing.input-per-million", "0.10")));

		AppProperties properties = binder.bindOrCreate("consistency", AppProperties.class);

		assertThat(properties.llm().mode()).isEqualTo(LlmMode.CACHE_ONLY);
		assertThat(properties.llm().effort()).isEqualTo("low");
		assertThat(properties.llm().timeout()).isEqualTo(Duration.ofSeconds(120));
		assertThat(properties.llm().extractionMaxTokens()).isEqualTo(8192);
		assertThat(properties.llm().structuredOutput()).isTrue();
		assertThat(properties.llm().pricing().inputPerMillion()).isEqualTo(0.10);
		assertThat(properties.llm().pricing().isSet()).isFalse();
	}

	@Test
	void toStringHidesTheKey() {
		assertThat(llm("sk-secret", null).toString()).doesNotContain("sk-secret").contains("apiKey=****");
	}

	private static AppProperties.Llm llm(String apiKey, LlmMode mode) {
		return new AppProperties.Llm("./llm-cache", "model", "model", apiKey, mode, Duration.ofSeconds(60), 3, "low",
				12000, 8192, true, new AppProperties.Pricing(null, null));
	}
}
