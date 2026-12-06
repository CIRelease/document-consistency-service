package com.manish.consistency.service.conflict;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import com.manish.consistency.service.fact.AttributeKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FactTermsTest {

	private static final double THRESHOLD = 0.30;

	@Test
	void foldsCaseAccentsAndPunctuationAndDropsStopWordsNumbersAndSingleLetters() {
		assertThat(FactTerms.of("Meal allowance (more than 5 hours away)", "rate"))
				.containsExactly("allowance", "away", "hour", "meal", "rate");
		assertThat(FactTerms.of("Café Société", "Annual-Leave entitlement, per year"))
				.containsExactly("annual", "cafe", "entitlement", "leave", "societe", "year");
		assertThat(FactTerms.of("A", "of the 2026 x")).isEmpty();
	}

	@Test
	void keepsAlphanumericCodes() {
		assertThat(FactTerms.of("Contract CX-26-001", "FY2026 budget")).containsExactly("budget", "contract", "cx",
				"fy2026");
	}

	@ParameterizedTest
	@CsvSource({
			"policies, policy",
			"hours, hour",
			"debtors, debtor",
			"addresses, address",
			"status, status",
			"analysis, analysis",
			"business, business",
			"gas, gas",
			"days, day",
	})
	void foldsSimplePlurals(String word, String expected) {
		assertThat(FactTerms.singular(word)).isEqualTo(expected);
	}

	@Test
	void mealAllowancePairWithDifferentAttributeKeysIsSimilarEnough() {
		Set<String> daily = FactTerms.of("Business travel meal allowance", "daily maximum");
		Set<String> rate = FactTerms.of("Meal allowance (more than 5 hours away)", "rate");

		assertThat(AttributeKeys.of("daily maximum")).isNotEqualTo(AttributeKeys.of("rate"));
		assertThat(FactTerms.similarity(daily, rate)).isGreaterThanOrEqualTo(THRESHOLD).isCloseTo(4.0 / 11, within());
	}

	@Test
	void unrelatedFactsShareNothing() {
		assertThat(FactTerms.similarity(FactTerms.of("Annual leave", "entitlement"),
				FactTerms.of("Company car", "fuel card limit"))).isZero();
	}

	@Test
	void similarityIsSymmetricAndOneForTheSameTerms() {
		Set<String> a = FactTerms.of("Head office", "rent");
		Set<String> b = FactTerms.of("Head office", "service charge");

		assertThat(FactTerms.similarity(a, b)).isEqualTo(FactTerms.similarity(b, a));
		assertThat(FactTerms.similarity(a, a)).isEqualTo(1.0);
		assertThat(FactTerms.similarity(a, Set.of())).isZero();
	}

	private static org.assertj.core.data.Offset<Double> within() {
		return org.assertj.core.data.Offset.offset(1e-9);
	}
}
