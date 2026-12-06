package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class QuoteMatcherTest {

	private static final String CHUNK = "The board approved the “Travel Policy” on 3 March.\n"
			+ "Claims must be submitted within 30 days – no exceptions. Staff can’t claim alcohol.";

	@Test
	void exactQuoteReturnsTheSameText() {
		assertThat(QuoteMatcher.find(CHUNK, "Claims must be submitted within 30 days"))
				.hasValue("Claims must be submitted within 30 days");
	}

	@Test
	void straightQuotesAndApostrophesMatchCurlyOnesAndReturnTheOriginalSpan() {
		assertThat(QuoteMatcher.find(CHUNK, "approved the \"Travel Policy\" on 3 March"))
				.hasValue("approved the “Travel Policy” on 3 March");
		assertThat(QuoteMatcher.find(CHUNK, "Staff can't claim alcohol.")).hasValue("Staff can’t claim alcohol.");
	}

	@Test
	void whitespaceRunsLineBreaksAndNonBreakingSpacesMatchASpace() {
		assertThat(QuoteMatcher.find(CHUNK, "on 3 March. Claims   must")).hasValue("on 3 March.\nClaims must");
		assertThat(QuoteMatcher.find(CHUNK, "no exceptions. Staff")).hasValue("no exceptions. Staff");
	}

	@Test
	void dashVariantsMatch() {
		assertThat(QuoteMatcher.find(CHUNK, "30 days - no exceptions")).hasValue("30 days – no exceptions");
		assertThat(QuoteMatcher.find(CHUNK, "30 days — no exceptions")).hasValue("30 days – no exceptions");
	}

	@Test
	void surroundingWhitespaceInTheQuoteIsIgnored() {
		assertThat(QuoteMatcher.find(CHUNK, "  within 30 days\n")).hasValue("within 30 days");
	}

	@Test
	void nearMissesAreRejected() {
		assertThat(QuoteMatcher.find(CHUNK, "within 31 days")).isEmpty();
		assertThat(QuoteMatcher.find(CHUNK, "claims must be submitted")).as("case-sensitive").isEmpty();
		assertThat(QuoteMatcher.find(CHUNK, "The board approved ... on 3 March")).as("no elision").isEmpty();
		assertThat(QuoteMatcher.find(CHUNK, "Claims must be submitted within thirty days")).isEmpty();
	}

	@Test
	void blankOrMissingQuotesNeverMatch() {
		assertThat(QuoteMatcher.find(CHUNK, "   ")).isEmpty();
		assertThat(QuoteMatcher.find(CHUNK, null)).isEmpty();
		assertThat(QuoteMatcher.find(null, "x")).isEmpty();
	}
}
