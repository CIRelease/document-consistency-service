package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AttributeKeysTest {

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource(delimiter = ';', value = {
			"Annual Revenue; annual revenue",
			"annual-revenue; annual revenue",
			"The annual revenue; annual revenue",
			"  Notice   period (days) ; notice period days",
			"Café opening hours; cafe opening hours",
			"Headcount: FTE; headcount fte",
			"Theatre budget; theatre budget",
	})
	void normalisesForLookup(String attribute, String key) {
		assertThat(AttributeKeys.of(attribute)).isEqualTo(key);
	}
}
