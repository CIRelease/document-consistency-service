package com.manish.consistency.model.fact;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * A fact's value as written and as normalised by code. Only the fields that apply to the type are set.
 *
 * @param type           the normalised type; {@link FactValueType#TEXT} when parsing failed
 * @param text           the value as written in the document
 * @param number         amount (MONEY), percentage points (PERCENT), number (NUMBER) or count of units (DURATION)
 * @param unit           ISO currency code (MONEY), unit word (NUMBER) or DAYS, WEEKS, MONTHS, QUARTERS, YEARS
 *                       (DURATION)
 * @param date           the date (DATE)
 * @param durationMonths the duration in months, only when the conversion is exact (DURATION)
 */
public record FactValue(FactValueType type, String text, BigDecimal number, String unit, LocalDate date,
		BigDecimal durationMonths) {

	public FactValue {
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(text, "text");
	}

	/** A value kept as written. */
	public static FactValue text(String text) {
		return new FactValue(FactValueType.TEXT, text, null, null, null, null);
	}
}
