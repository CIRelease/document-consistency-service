package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.cell;
import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.conflict.ConflictRules.SkipReason;
import org.junit.jupiter.api.Test;

class ConflictRulesTest {

	@Test
	void differentDatedPeriodsAreDifferentFacts() {
		assertThat(ConflictRules.skip(
				fact(1, "Example Ltd", "revenue", "FY2025", "£12.1m", FactValueType.MONEY),
				current(2, "Example Ltd", "revenue", "FY2026", "£14.0m", FactValueType.MONEY)))
				.contains(SkipReason.QUALIFIER);
		assertThat(ConflictRules.skip(
				fact(1, "Headcount", "Derby", "Sep-25", "120", FactValueType.NUMBER),
				current(2, "Headcount", "Derby", "as at 31 Dec 2025", "118", FactValueType.NUMBER)))
				.contains(SkipReason.QUALIFIER);
	}

	@Test
	void qualifiersWithoutADateAreLeftToTheJudge() {
		// The judge can tell "first 10,000 miles" and "thereafter" apart; code cannot tell them from a contradiction.
		assertThat(ConflictRules.skip(
				fact(1, "Mileage", "rate", "first 10,000 miles", "45p per mile", FactValueType.MONEY),
				fact(2, "Mileage", "rate", "thereafter", "25p per mile", FactValueType.MONEY))).isEmpty();
		assertThat(ConflictRules.skip(
				fact(1, "Annual leave", "entitlement", "from 1 April 2026", "27 days", FactValueType.DURATION),
				current(2, "Paid holiday", "entitlement", "each holiday year", "25 days", FactValueType.DURATION)))
				.isEmpty();
	}

	@Test
	void anEffectiveFromDateIsNotAPeriod() {
		// A value that applies from a date may replace one stated for an earlier period.
		assertThat(ConflictRules.skip(
				fact(1, "Annual leave", "entitlement", "with effect from 1 April 2026", "27 days",
						FactValueType.DURATION),
				current(2, "Annual leave", "entitlement", "FY2025", "25 days", FactValueType.DURATION))).isEmpty();
	}

	@Test
	void twoCellsWithDifferentColumnHeadersAreDifferentFacts() {
		assertThat(ConflictRules.skip(
				cell(1, "Aged creditors", "Water Services Ltd", "30–60 days", "12000", FactValueType.NUMBER),
				Snapshots.fact(2, Snapshots.OTHER_DOCUMENT, FactSource.SPREADSHEET, "Suppliers", "Water Services Ltd",
						"Payment terms (days)", "60", FactValueType.NUMBER)))
				.contains(SkipReason.QUALIFIER);
	}

	@Test
	void datedPeriodsAreRecognised() {
		assertThat(List.of("FY2025", "FY26", "fy 2025/26", "Sep-25", "Sept '25", "as at 31 March 2026", "2025"))
				.allMatch(ConflictRules::datedPeriod);
		assertThat(Arrays.asList("each holiday year", "per day", "first 10,000 miles", "from 1 April 2026",
				"2026 onwards", "Payment terms (days)", "market 25", "octane 95", null))
				.noneMatch(ConflictRules::datedPeriod);
	}

	@Test
	void theSameSentenceInAnotherDocumentIsDismissed() {
		FactSnapshot repeated = Snapshots.withQuote(
				fact(1, "Meal allowance", "daily maximum", null, "£35 per day", FactValueType.MONEY),
				"The daily meal allowance is £35 per day.");
		FactSnapshot original = Snapshots.withQuote(
				current(2, "Subsistence", "meal limit", null, "£35", FactValueType.MONEY),
				"  the DAILY meal allowance is £35 per day  ");

		assertThat(ConflictRules.skip(repeated, original)).contains(SkipReason.SAME_SENTENCE);
	}

	@Test
	void twoFactsFromOneSentenceAreDismissed() {
		String sentence = "Mileage is paid at 45p per mile for the first 10,000 miles, then 25p per mile.";
		FactSnapshot first = Snapshots.withQuote(
				fact(1, "Mileage", "rate", "first 10,000 miles", "45p per mile", FactValueType.MONEY), sentence);
		FactSnapshot then = Snapshots.withQuote(
				fact(2, "Mileage", "rate", "after 10,000 miles", "25p per mile", FactValueType.MONEY), sentence);

		assertThat(ConflictRules.skip(first, then)).contains(SkipReason.SAME_SENTENCE);
	}

	@Test
	void differentQuotesWithIdenticalValuesGoThroughTheNormalRules() {
		FactSnapshot handbook = Snapshots.withQuote(
				fact(1, "Meal allowance", "daily maximum", null, "£35 per day", FactValueType.MONEY),
				"Meals are reimbursed up to £35 per day.");
		FactSnapshot memo = Snapshots.withQuote(
				current(2, "Meal allowance", "daily maximum", null, "£35 per day", FactValueType.MONEY),
				"The meal allowance remains £35 per day.");
		FactSnapshot changed = Snapshots.withQuote(
				current(3, "Meal allowance", "daily maximum", null, "£40 per day", FactValueType.MONEY),
				"The meal allowance rises to £40 per day.");

		assertThat(ConflictRules.skip(handbook, memo)).contains(SkipReason.SAME_VALUE);
		assertThat(ConflictRules.skip(handbook, changed)).isEmpty();
	}

	@Test
	void sentencesAreFoldedButNeverTruncated() {
		assertThat(ConflictRules.foldSentence("  Café: £35 — per day!  ")).isEqualTo("cafe 35 per day");
		String longSentence = "word ".repeat(200);
		assertThat(ConflictRules.sameSentence(longSentence + "one.", longSentence + "two.")).isFalse();
		assertThat(ConflictRules.sameSentence("—", "...")).isFalse();
	}

	@Test
	void qualifiersAreComparedFolded() {
		assertThat(ConflictRules.skip(
				fact(1, "Example Ltd", "revenue", "FY 2025", "£12.1m", FactValueType.MONEY),
				current(2, "Example Ltd", "revenue", "fy2025", "£14.0m", FactValueType.MONEY))).isEmpty();
	}

	@Test
	void aQualifierOnOneSideOnlyIsStillJudged() {
		assertThat(ConflictRules.skip(
				fact(1, "Example Ltd", "revenue", "FY2025", "£12.1m", FactValueType.MONEY),
				current(2, "Example Ltd", "revenue", null, "£14.0m", FactValueType.MONEY))).isEmpty();
	}

	@Test
	void differentCurrenciesAreNotComparable() {
		assertThat(ConflictRules.skip(
				fact(1, "List price", "basic plan", null, "£100", FactValueType.MONEY),
				current(2, "List price", "basic plan", null, "€117", FactValueType.MONEY)))
				.contains(SkipReason.CURRENCY);
	}

	@Test
	void anUnknownCurrencyIsStillCompared() {
		assertThat(ConflictRules.skip(
				fact(1, "Budget", "training", null, "£5,000", FactValueType.MONEY),
				current(2, "Budget", "training", null, "6,000", FactValueType.MONEY))).isEmpty();
	}

	@Test
	void differentRateBasesAreNotComparable() {
		assertThat(ConflictRules.skip(
				fact(1, "Travel", "subsistence", null, "£35 per day", FactValueType.MONEY),
				fact(2, "Travel", "subsistence", null, "£120 per night", FactValueType.MONEY)))
				.contains(SkipReason.RATE_BASIS);
	}

	@Test
	void anUnknownRateBasisIsStillCompared() {
		// The basis is often written outside the value ("£35" with the qualifier "per day"), like the currency.
		assertThat(ConflictRules.skip(
				fact(1, "Company", "meal allowance", "per day", "£35", FactValueType.MONEY),
				fact(2, "Meal allowance (more than 5 hours away)", "rate or limit", null, "£30 per day",
						FactValueType.MONEY))).isEmpty();
		assertThat(ConflictRules.skip(
				fact(1, "Travel", "subsistence", null, "£35 per day", FactValueType.MONEY),
				fact(2, "Travel", "subsistence", null, "£35", FactValueType.MONEY)))
				.contains(SkipReason.SAME_VALUE);
	}

	@Test
	void twoParsedValuesOfDifferentTypesAreNotComparable() {
		assertThat(ConflictRules.skip(
				fact(1, "Price increase", "cap", null, "£50", FactValueType.MONEY),
				current(2, "Price increase", "cap", null, "5%", FactValueType.PERCENT)))
				.contains(SkipReason.VALUE_TYPE);
	}

	@Test
	void aValueKeptAsTextIsLeftToTheJudge() {
		// "£30 to £35 per day" and "27 days plus bank holidays" do not parse, which says nothing about comparability.
		assertThat(ConflictRules.skip(
				fact(1, "Meal allowance", "rate", null, "£30 per day", FactValueType.MONEY),
				fact(2, "Meal allowance", "rate", null, "£30 to £35 per day", FactValueType.MONEY))).isEmpty();
		assertThat(ConflictRules.skip(
				fact(1, "Annual leave", "entitlement", null, "27 days plus bank holidays", FactValueType.DURATION),
				current(2, "Annual leave", "entitlement", null, "25 days", FactValueType.DURATION))).isEmpty();
	}

	@Test
	void theSameValueIsAgreement() {
		assertThat(ConflictRules.skip(
				fact(1, "Example Ltd", "revenue", null, "£12.10m", FactValueType.MONEY),
				current(2, "Example Ltd", "revenue", null, "£12.1m", FactValueType.MONEY)))
				.contains(SkipReason.SAME_VALUE);
		assertThat(ConflictRules.skip(
				fact(1, "Policy", "review date", null, "31 March 2026", FactValueType.DATE),
				current(2, "Policy", "review date", null, "2026-03-31", FactValueType.DATE)))
				.contains(SkipReason.SAME_VALUE);
		assertThat(ConflictRules.skip(
				fact(1, "Contract", "term", null, "2 years", FactValueType.DURATION),
				current(2, "Contract", "term", null, "24 months", FactValueType.DURATION)))
				.contains(SkipReason.SAME_VALUE);
		assertThat(ConflictRules.skip(
				fact(1, "Finance", "approver", null, "Chief Financial Officer", FactValueType.TEXT),
				current(2, "Finance", "approver", null, "chief financial officer.", FactValueType.TEXT)))
				.contains(SkipReason.SAME_VALUE);
	}

	@Test
	void theSameNumberWithOppositeBoundsIsJudged() {
		assertThat(ConflictRules.skip(
				fact(1, "Board approval", "threshold", null, "up to £1m", FactValueType.MONEY),
				current(2, "Board approval", "threshold", null, "above £1m", FactValueType.MONEY))).isEmpty();
		assertThat(ConflictRules.skip(
				fact(1, "Board approval", "threshold", null, "up to £1m", FactValueType.MONEY),
				current(2, "Board approval", "threshold", null, "£1m", FactValueType.MONEY))).isEmpty();
	}

	@Test
	void theSameBoundAndNumberIsAgreement() {
		assertThat(ConflictRules.skip(
				fact(1, "Board approval", "threshold", null, "up to £1m", FactValueType.MONEY),
				current(2, "Board approval", "threshold", null, "up to £1,000,000", FactValueType.MONEY)))
				.contains(SkipReason.SAME_VALUE);
	}

	@Test
	void differentValuesAreJudged() {
		assertThat(ConflictRules.skip(
				fact(1, "Business travel meal allowance", "daily maximum", null, "£35 per day", FactValueType.MONEY),
				fact(2, "Meal allowance (more than 5 hours away)", "rate", null, "£30 per day", FactValueType.MONEY)))
				.isEmpty();
	}

	@Test
	void twoCellsOfTheSameSheetAreNeverCompared() {
		assertThat(ConflictRules.skip(
				cell(1, "Debtors", "Acme Ltd", "Balance", "12000", FactValueType.NUMBER),
				cell(2, "Debtors", "Beta Ltd", "Balance", "9000", FactValueType.NUMBER)))
				.contains(SkipReason.SAME_SHEET);
	}

	@Test
	void cellsOfDifferentSheetsOrDocumentsAreCompared() {
		assertThat(ConflictRules.skip(
				cell(1, "Summary", "Revenue", "FY2026", "14000000", FactValueType.NUMBER),
				cell(2, "P&L", "Revenue", "FY2026", "14500000", FactValueType.NUMBER))).isEmpty();
		assertThat(ConflictRules.skip(
				cell(1, "Debtors", "Acme Ltd", "Balance", "12000", FactValueType.NUMBER),
				Snapshots.fact(2, Snapshots.OTHER_DOCUMENT, FactSource.SPREADSHEET, "Debtors", "Acme Ltd", "Balance",
						"11000", FactValueType.NUMBER))).isEmpty();
	}
}
