package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ValueNormaliserTest {

	@ParameterizedTest(name = "{0} -> {1} {2}")
	@CsvSource(delimiter = ';', value = {
			"€14.2m; 14200000; EUR",
			"£12.1m; 12100000; GBP",
			"£1,250,000; 1250000; GBP",
			"£1,250,000.00; 1250000; GBP",
			"£2.5 million; 2500000; GBP",
			"$3bn; 3000000000; USD",
			"US$ 450k; 450000; USD",
			"EUR 14.2m; 14200000; EUR",
			"14.2m EUR; 14200000; EUR",
			"12 million pounds; 12000000; GBP",
			"(£1.2m); -1200000; GBP",
			"-£300; -300; GBP",
			"£0.75; 0.75; GBP",
	})
	void parsesMoney(String text, String amount, String currency) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.MONEY);

		assertThat(value.type()).isEqualTo(FactValueType.MONEY);
		assertThat(value.number()).isEqualByComparingTo(amount);
		assertThat(value.unit()).isEqualTo(currency);
		assertThat(value.text()).isEqualTo(text);
	}

	@ParameterizedTest(name = "{0} -> {1} {2}")
	@CsvSource(delimiter = ';', value = {
			"£35 per day; 35; GBP/day",
			"£140 per night; 140; GBP/night",
			"45p per mile; 0.45; GBP/mile",
			"45 pence per mile; 0.45; GBP/mile",
			"£50 per occasion; 50; GBP/occasion",
			"€20 per person; 20; EUR/person",
			"£30,000 per annum; 30000; GBP/year",
			"£1.2m per year; 1200000; GBP/year",
			"45p; 0.45; GBP",
			"up to £50 per occasion; 50; GBP/occasion",
	})
	void parsesMoneyRatesAndPence(String text, String amount, String unit) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.MONEY);

		assertThat(value.type()).isEqualTo(FactValueType.MONEY);
		assertThat(value.number()).isEqualByComparingTo(amount);
		assertThat(value.unit()).isEqualTo(unit);
		assertThat(value.text()).as("kept as written").isEqualTo(text);
	}

	@Test
	void ratesWithTheSameBasisAreComparable() {
		FactValue first = ValueNormaliser.normalise("£35 per day", FactValueType.MONEY);
		FactValue second = ValueNormaliser.normalise("£30 per day", FactValueType.MONEY);

		assertThat(first.unit()).isEqualTo("GBP/day").isEqualTo(second.unit());
		assertThat(first.number()).isEqualByComparingTo("35");
		assertThat(second.number()).isEqualByComparingTo("30");
		assertThat(ValueNormaliser.normalise("£35 per night", FactValueType.MONEY).unit())
				.as("a different basis is a different unit").isEqualTo("GBP/night");
	}

	@ParameterizedTest(name = "{0} ({1}) -> {2} {3}")
	@CsvSource(delimiter = ';', nullValues = "-", value = {
			"up to £50; MONEY; 50; GBP",
			"at least £1,000; MONEY; 1000; GBP",
			"no more than 250 employees; NUMBER; 250; employees",
			"at least 3%; PERCENT; 3; -",
			"a maximum of 10%; PERCENT; 10; -",
			"within fourteen days; DURATION; 14; DAYS",
			"up to 30 days; DURATION; 30; DAYS",
			"at least 18 months; DURATION; 18; MONTHS",
	})
	void leadingBoundsAreIgnoredWhenParsingButKeptInTheText(String text, FactValueType type, String number,
			String unit) {
		FactValue value = ValueNormaliser.normalise(text, type);

		assertThat(value.type()).isEqualTo(type);
		assertThat(value.number()).isEqualByComparingTo(number);
		assertThat(value.unit()).isEqualTo(unit);
		assertThat(value.text()).isEqualTo(text);
	}

	@ParameterizedTest(name = "{0} -> {1} {2}")
	@CsvSource(delimiter = ';', value = {
			"zero days; 0; DAYS",
			"thirteen weeks; 13; WEEKS",
			"fourteen days; 14; DAYS",
			"fifteen years; 15; YEARS",
			"nineteen months; 19; MONTHS",
			"twenty working days; 20; WORKING_DAYS",
			"thirty days; 30; DAYS",
			"sixty days; 60; DAYS",
			"ninety days; 90; DAYS",
	})
	void numberWordsUpToTwentyAndRoundTens(String text, String count, String unit) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.DURATION);

		assertThat(value.type()).isEqualTo(FactValueType.DURATION);
		assertThat(value.number()).isEqualByComparingTo(count);
		assertThat(value.unit()).isEqualTo(unit);
	}

	@Test
	void similarAmountsInDifferentCurrenciesAreNeverConfused() {
		FactValue euros = ValueNormaliser.normalise("€14.2m", FactValueType.MONEY);
		FactValue pounds = ValueNormaliser.normalise("£12.1m", FactValueType.MONEY);

		assertThat(euros.number()).isEqualByComparingTo("14200000").isNotEqualByComparingTo("14.2");
		assertThat(euros.unit()).isEqualTo("EUR");
		assertThat(pounds.number()).isEqualByComparingTo("12100000");
		assertThat(pounds.unit()).isEqualTo("GBP");
		assertThat(euros.number()).isNotEqualByComparingTo(pounds.number());
	}

	@Test
	void decimalsAreKeptExactly() {
		FactValue first = ValueNormaliser.normalise("1.41", FactValueType.NUMBER);
		FactValue second = ValueNormaliser.normalise("1.3", FactValueType.NUMBER);

		assertThat(first.number()).isEqualTo(new BigDecimal("1.41"));
		assertThat(second.number()).isEqualTo(new BigDecimal("1.3"));
		assertThat(first.number()).isNotEqualByComparingTo("141").isNotEqualByComparingTo("1.4");
		assertThat(second.number()).isNotEqualByComparingTo("13");
		assertThat(first.number().compareTo(second.number())).isPositive();
	}

	@ParameterizedTest(name = "{0} -> {1} {2}")
	@CsvSource(delimiter = ';', nullValues = "-", value = {
			"1,250; 1250; -",
			"1.41x; 1.41; x",
			"250 employees; 250; employees",
			"12k staff; 12000; staff",
			"12 kilometres; 12; kilometres",
			"3.5 million; 3500000; -",
	})
	void parsesNumbers(String text, String number, String unit) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.NUMBER);

		assertThat(value.type()).isEqualTo(FactValueType.NUMBER);
		assertThat(value.number()).isEqualByComparingTo(number);
		assertThat(value.unit()).isEqualTo(unit);
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource(delimiter = ';', value = {
			"12.5%; 12.5",
			"12.5 %; 12.5",
			"12.5 per cent; 12.5",
			"7 percent; 7",
			"(3%); -3",
	})
	void parsesPercentages(String text, String points) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.PERCENT);

		assertThat(value.type()).isEqualTo(FactValueType.PERCENT);
		assertThat(value.number()).isEqualByComparingTo(points);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "2026-03-31", "31 March 2026", "31st March 2026", "31st of March 2026", "31 Mar 2026",
			"March 31, 2026", "March 31st 2026", "31/03/2026", "31.03.2026", "Tuesday, 31 March 2026" })
	void parsesDates(String text) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.DATE);

		assertThat(value.type()).isEqualTo(FactValueType.DATE);
		assertThat(value.date()).isEqualTo(LocalDate.of(2026, 3, 31));
	}

	@Test
	void numericDatesAreDayFirst() {
		assertThat(ValueNormaliser.normalise("04/05/2026", FactValueType.DATE).date())
				.isEqualTo(LocalDate.of(2026, 5, 4));
	}

	@ParameterizedTest(name = "{0} -> {1} {2}, {3} months")
	@CsvSource(delimiter = ';', nullValues = "-", value = {
			"annually; 1; YEARS; 12",
			"Annually; 1; YEARS; 12",
			"every two years; 2; YEARS; 24",
			"every year; 1; YEARS; 12",
			"a year; 1; YEARS; 12",
			"18 months; 18; MONTHS; 18",
			"12-month; 12; MONTHS; 12",
			"three-year term; 3; YEARS; 36",
			"1.5 years; 1.5; YEARS; 18",
			"quarterly; 1; QUARTERS; 3",
			"half-yearly; 6; MONTHS; 6",
			"30 days; 30; DAYS; -",
			"within 30 days; 30; DAYS; -",
			"10 working days; 10; WORKING_DAYS; -",
			"six weeks; 6; WEEKS; -",
			"weekly; 1; WEEKS; -",
	})
	void parsesDurations(String text, String count, String unit, String months) {
		FactValue value = ValueNormaliser.normalise(text, FactValueType.DURATION);

		assertThat(value.type()).isEqualTo(FactValueType.DURATION);
		assertThat(value.number()).isEqualByComparingTo(count);
		assertThat(value.unit()).isEqualTo(unit);
		if (months == null) {
			assertThat(value.durationMonths()).as("30 days is not exactly one month").isNull();
		}
		else {
			assertThat(value.durationMonths()).isEqualByComparingTo(months);
		}
	}

	@ParameterizedTest(name = "{1}: {0}")
	@CsvSource(delimiter = ';', value = {
			"£10–12m; MONEY",
			"£10m to £12m; MONEY",
			"approximately £12m; MONEY",
			"about £35 per day; MONEY",
			"£45p; MONEY",
			"45p per; MONEY",
			"£35 per day per person; MONEY",
			"twenty-one days; DURATION",
			"£12m); MONEY",
			"£12m €3m; MONEY",
			"twelve million; MONEY",
			"5-10%; PERCENT",
			"March 2026; DATE",
			"FY2026; DATE",
			"31 February 2026; DATE",
			"13/13/2026; DATE",
			"biannually; DURATION",
			"several months; DURATION",
			"12.5%; NUMBER",
			"1.2.3; NUMBER",
	})
	void keepsUnparseableValuesAsText(String text, FactValueType claimed) {
		FactValue value = ValueNormaliser.normalise(text, claimed);

		assertThat(value.type()).isEqualTo(FactValueType.TEXT);
		assertThat(value.text()).isEqualTo(text);
		assertThat(value.number()).isNull();
		assertThat(value.date()).isNull();
	}

	@Test
	void valuesThatDoNotFitTheColumnAreText() {
		assertThat(ValueNormaliser.normalise("£999,999,999,999,999,999", FactValueType.MONEY).type())
				.isEqualTo(FactValueType.TEXT);
		assertThat(ValueNormaliser.normalise("0.0000001", FactValueType.NUMBER).type())
				.isEqualTo(FactValueType.TEXT);
	}

	@Test
	void textStaysText() {
		assertThat(ValueNormaliser.normalise("Jane Smith", FactValueType.TEXT)).isEqualTo(FactValue.text("Jane Smith"));
	}

	@Test
	void aboveBelowAndExceedingAreBoundsSoTheAmountStillParses() {
		FactValue above = ValueNormaliser.normalise("above £1m", FactValueType.MONEY);
		FactValue upTo = ValueNormaliser.normalise("up to £1m", FactValueType.MONEY);

		assertThat(above.type()).isEqualTo(FactValueType.MONEY);
		assertThat(above.number()).isEqualByComparingTo("1000000");
		assertThat(above.text()).isEqualTo("above £1m");
		assertThat(upTo.number()).isEqualByComparingTo(above.number());
		assertThat(ValueNormaliser.normalise("below 5%", FactValueType.PERCENT).number()).isEqualByComparingTo("5");
		assertThat(ValueNormaliser.normalise("exceeding £500", FactValueType.MONEY).number())
				.isEqualByComparingTo("500");
	}

	@Test
	void recoversARateBasisFromAQualifierThatIsOnlyTheBasis() {
		FactValue amount = ValueNormaliser.normalise("£35", FactValueType.MONEY);

		assertThat(ValueNormaliser.recoverRateBasis(amount, "per day", "The meal allowance is £35.")).hasValueSatisfying(
				recovered -> {
					assertThat(recovered.value().unit()).isEqualTo("GBP/day");
					assertThat(recovered.value().number()).isEqualByComparingTo("35");
					assertThat(recovered.value().text()).isEqualTo("£35");
					assertThat(recovered.fromQualifier()).isTrue();
				});
		assertThat(ValueNormaliser.recoverRateBasis(amount, "Per Night.", "x"))
				.hasValueSatisfying(recovered -> assertThat(recovered.value().unit()).isEqualTo("GBP/night"));
		assertThat(ValueNormaliser.recoverRateBasis(amount, "per annum", "x"))
				.hasValueSatisfying(recovered -> assertThat(recovered.value().unit()).isEqualTo("GBP/year"));
	}

	@Test
	void recoversARateBasisWrittenRightAfterTheValueInTheQuote() {
		FactValue amount = ValueNormaliser.normalise("£35", FactValueType.MONEY);

		assertThat(ValueNormaliser.recoverRateBasis(amount, null, "Meals are reimbursed up to £35 per day."))
				.hasValueSatisfying(recovered -> {
					assertThat(recovered.value().unit()).isEqualTo("GBP/day");
					assertThat(recovered.fromQualifier()).isFalse();
				});
		assertThat(ValueNormaliser.recoverRateBasis(ValueNormaliser.normalise("45p", FactValueType.MONEY), "FY2026",
				"Mileage is paid at 45p per mile.")).hasValueSatisfying(
						recovered -> assertThat(recovered.value().unit()).isEqualTo("GBP/mile"));
	}

	@Test
	void leavesTheValueAloneWhenNoBasisIsStated() {
		FactValue amount = ValueNormaliser.normalise("£35", FactValueType.MONEY);

		// A qualifier that is more than a basis is a condition or period, not a basis.
		assertThat(ValueNormaliser.recoverRateBasis(amount, "per day when travelling", "£35 is paid.")).isEmpty();
		// "per" not right after the value.
		assertThat(ValueNormaliser.recoverRateBasis(amount, null, "£35 is paid per day.")).isEmpty();
		// The value inside a longer number.
		assertThat(ValueNormaliser.recoverRateBasis(ValueNormaliser.normalise("35", FactValueType.MONEY), null,
				"Fees of 135 per day apply.")).isEmpty();
		// Already a rate, or not an amount.
		assertThat(ValueNormaliser.recoverRateBasis(ValueNormaliser.normalise("£35 per day", FactValueType.MONEY),
				"per night", "x")).isEmpty();
		assertThat(ValueNormaliser.recoverRateBasis(ValueNormaliser.normalise("30 days", FactValueType.DURATION),
				"per year", "x")).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = ';', value = {
			"£1m; EXACT",
			"up to £1m; AT_MOST",
			"Up to a maximum of £50; AT_MOST",
			"within 30 days; AT_MOST",
			"no more than 3; AT_MOST",
			"max. 10; AT_MOST",
			"≤ £500,000; AT_MOST",
			"<= 10%; AT_MOST",
			"less than £1m; LESS_THAN",
			"under 18; LESS_THAN",
			"below 5%; LESS_THAN",
			"< 10; LESS_THAN",
			"at least 3%; AT_LEAST",
			"a minimum of 2; AT_LEAST",
			"≥ 5; AT_LEAST",
			"above £1m; MORE_THAN",
			"more than 5 hours; MORE_THAN",
			"over £10,000; MORE_THAN",
			"exceeding £500; MORE_THAN",
			"> 10%; MORE_THAN",
			"about £12m; EXACT",
	})
	void readsTheBoundInFrontOfAValue(String text, ValueNormaliser.Bound expected) {
		assertThat(ValueNormaliser.bound(text)).isEqualTo(expected);
	}
}
