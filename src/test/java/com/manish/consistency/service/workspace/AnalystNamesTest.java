package com.manish.consistency.service.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.manish.consistency.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class AnalystNamesTest {

	@Test
	void trimsAndCollapsesWhitespace() {
		assertThat(AnalystNames.normalise("  Jane   Doe \t")).isEqualTo("Jane Doe");
	}

	@Test
	void acceptsBothLengthBounds() {
		assertThat(AnalystNames.normalise("Jo")).isEqualTo("Jo");
		assertThat(AnalystNames.normalise("a".repeat(60))).hasSize(60);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   ", "J", "  J  "})
	void rejectsBlankOrTooShort(String name) {
		assertThatThrownBy(() -> AnalystNames.normalise(name)).isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void rejectsTooLong() {
		assertThatThrownBy(() -> AnalystNames.normalise("a".repeat(61))).isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void rejectsControlCharacters() {
		assertThatThrownBy(() -> AnalystNames.normalise("Jane\u0000Doe")).isInstanceOf(InvalidRequestException.class);
	}
}
