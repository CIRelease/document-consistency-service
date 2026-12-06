package com.manish.consistency.config;

import com.manish.consistency.client.FakeLlmClient;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the application's LLM client with a {@link FakeLlmClient} in every integration test, so tests never call
 * the real API and can script replies.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeLlmConfig {

	@Bean
	@Primary
	FakeLlmClient fakeLlmClient() {
		return new FakeLlmClient();
	}
}
