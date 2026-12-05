package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class AnalystPageControllerTest {

	@ParameterizedTest
	@ValueSource(strings = {
			"/\t/evil.com",
			"/\n/evil.com",
			"/\r/evil.com",
			"/\\evil.com",
			"//evil.com",
			"https://evil.com",
			"evil.com",
			"/analyst",
			"/analyst?next=/audit",
			"/docs with space",
			"/\u007F/evil.com"
	})
	void unsafeNextFallsBackToDocumentsPage(String next) {
		assertThat(AnalystPageController.safeNext(next)).isEqualTo("/");
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingNextFallsBackToDocumentsPage(String next) {
		assertThat(AnalystPageController.safeNext(next)).isEqualTo("/");
	}

	@Test
	void localPathWithQueryIsKept() {
		assertThat(AnalystPageController.safeNext("/audit?x=1")).isEqualTo("/audit?x=1");
	}
}
