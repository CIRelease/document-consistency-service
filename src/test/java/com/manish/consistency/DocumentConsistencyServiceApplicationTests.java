package com.manish.consistency;

import static org.assertj.core.api.Assertions.assertThat;

import com.manish.consistency.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class DocumentConsistencyServiceApplicationTests {

	@Autowired
	private AppProperties appProperties;

	@Test
	void contextLoads() {
		assertThat(appProperties.storage().directory()).isNotBlank();
		assertThat(appProperties.llm().extractionModel()).isNotBlank();
		assertThat(appProperties.llm().judgeModel()).isNotBlank();
		assertThat(appProperties.llm().hasApiKey()).isFalse();
	}
}
