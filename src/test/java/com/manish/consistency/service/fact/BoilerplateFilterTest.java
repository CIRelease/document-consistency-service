package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BoilerplateFilterTest {

	private static final String FOOTER = "Confidential. Internal use only.";

	@Test
	void repeatedSentenceIsKeptAtItsFirstOccurrenceOnly() {
		BoilerplateFilter filter = BoilerplateFilter.forDocument();

		BoilerplateFilter.FilteredText first = filter.apply("Revenue grew strongly.\n" + FOOTER);
		BoilerplateFilter.FilteredText second = filter.apply("Margins were stable.\n" + FOOTER);

		assertThat(first.text()).isEqualTo("Revenue grew strongly.\n" + FOOTER);
		assertThat(first.sentencesRemoved()).isZero();
		assertThat(second.text()).isEqualTo("Margins were stable.");
		assertThat(second.sentencesRemoved()).isEqualTo(2);
	}

	@Test
	void factWithoutDigitsSurvivesOnce() {
		String fact = "Staff refresh their training annually.";
		BoilerplateFilter filter = BoilerplateFilter.forDocument();

		assertThat(filter.apply(fact).text()).isEqualTo(fact);
		assertThat(filter.apply(fact).text()).isEmpty();
		assertThat(filter.apply("Intro. " + fact).text()).isEqualTo("Intro.");
	}

	@Test
	void repeatWithinOneTextIsRemoved() {
		BoilerplateFilter.FilteredText result = BoilerplateFilter.forDocument()
				.apply("The plan was approved. Costs fell. The plan was approved.");

		assertThat(result.text()).isEqualTo("The plan was approved. Costs fell.");
		assertThat(result.sentencesRemoved()).isEqualTo(1);
	}

	@Test
	void repeatedSentenceWithDigitsIsKept() {
		String repeated = "The notice period is 30 days.";
		BoilerplateFilter filter = BoilerplateFilter.forDocument();

		filter.apply(repeated);

		assertThat(filter.apply(repeated).text()).isEqualTo(repeated);
	}

	@Test
	void comparisonIgnoresCaseAndSpacing() {
		BoilerplateFilter filter = BoilerplateFilter.forDocument();

		filter.apply("Private and   confidential");

		assertThat(filter.apply("PRIVATE AND CONFIDENTIAL\nThe board approved the plan.").text())
				.isEqualTo("The board approved the plan.");
	}

	@Test
	void eachDocumentStartsFresh() {
		BoilerplateFilter.forDocument().apply(FOOTER);

		assertThat(BoilerplateFilter.forDocument().apply(FOOTER).text()).isEqualTo(FOOTER);
	}

	@Test
	void noneRemovesNothing() {
		BoilerplateFilter filter = BoilerplateFilter.none();
		filter.apply(FOOTER);

		assertThat(filter.apply(FOOTER).text()).isEqualTo(FOOTER);
	}
}
