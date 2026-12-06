package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.model.fact.FactValueType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DisplayFormatterTest {

	private final DisplayFormatter display = new DisplayFormatter(new AppProperties(
			new AppProperties.Storage("unused"),
			new AppProperties.Llm("unused", "model", "model", null, null, Duration.ofSeconds(1), 0, "low", 1000, 8192,
					true, new AppProperties.Pricing(null, null)),
			new AppProperties.Web("Europe/London"),
			new AppProperties.Extraction(false, 1, 1), AppProperties.Detection.defaults()));

	@ParameterizedTest(name = "{0} {1} {2} months={3} -> {4}")
	@CsvSource(delimiter = ';', nullValues = "-", value = {
			"MONEY; 14200000; EUR; -; 14,200,000 EUR",
			"MONEY; 35; GBP/day; -; 35 GBP/day",
			"MONEY; 0.45; GBP/mile; -; 0.45 GBP/mile",
			"PERCENT; 12.5; -; -; 12.5%",
			"NUMBER; 1.41; x; -; 1.41 x",
			"DURATION; 1; MONTHS; 1; 1 month",
			"DURATION; 18; MONTHS; 18; 18 months",
			"DURATION; 1; YEARS; 12; 12 months",
			"DURATION; 1; DAYS; -; 1 day",
			"DURATION; 30; DAYS; -; 30 days",
			"DURATION; 1; WORKING_DAYS; -; 1 working day",
			"DURATION; 1; WEEKS; -; 1 week",
			"DURATION; 2; WEEKS; -; 2 weeks",
	})
	void showsTheNormalisedValueWithSingularUnitsForOne(FactValueType type, String number, String unit,
			String months, String expected) {
		FactResponse fact = fact(type, new BigDecimal(number), unit, null,
				months == null ? null : new BigDecimal(months));

		assertThat(display.normalisedValue(fact)).isEqualTo(expected);
	}

	@ParameterizedTest(name = "{0} -> blank or date")
	@CsvSource(delimiter = ';', value = { "TEXT; ''", "DATE; 2026-03-31" })
	void textHasNoNormalisedFormAndDatesAreIso(FactValueType type, String expected) {
		FactResponse fact = fact(type, null, null, type == FactValueType.DATE ? LocalDate.of(2026, 3, 31) : null, null);

		assertThat(display.normalisedValue(fact)).isEqualTo(expected);
	}

	private static FactResponse fact(FactValueType type, BigDecimal number, String unit, LocalDate date,
			BigDecimal months) {
		return new FactResponse(1, 2, null, "¶1", FactCategory.OTHER, "Example Ltd", "attribute", "attribute", null,
				"as written", type, number, unit, date, months, "quote", FactSource.LLM, FactStatus.PENDING);
	}
}
