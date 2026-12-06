package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.cell;
import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.conflict.ConflictRules.SkipReason;
import org.junit.jupiter.api.Test;

class ConflictRulesTest {

	@Test
	void differentQualifiersAreDifferentFacts() {
		assertThat(ConflictRules.skip(
				fact(1, "Example Ltd", "revenue", "FY2025", "£12.1m", FactValueType.MONEY),
				current(2, "Example Ltd", "revenue", "FY2026", "£14.0m", FactValueType.MONEY)))
				.contains(SkipReason.QUALIFIER);
		assertThat(ConflictRules.skip(
				fact(1, "Mileage", "rate", "first 10,000 miles", "45p per mile", FactValueType.MONEY),
				fact(2, "Mileage", "rate", "thereafter", "25p per mile", FactValueType.MONEY)))
				.contains(SkipReason.QUALIFIER);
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
	void differentValueTypesAreNotComparable() {
		assertThat(ConflictRules.skip(
				fact(1, "Meal allowance", "rate", null, "£30 per day", FactValueType.MONEY),
				fact(2, "Meal allowance", "rate", null, "£30 to £35 per day", FactValueType.MONEY)))
				.contains(SkipReason.VALUE_TYPE);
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
