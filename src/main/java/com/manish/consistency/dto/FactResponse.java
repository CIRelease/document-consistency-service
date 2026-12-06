package com.manish.consistency.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.manish.consistency.model.document.LocationType;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;

/**
 * A fact found in a document, with its location and normalised value.
 *
 * @param valueNumber    amount, percentage points, number or count of duration units, when parsed
 * @param valueUnit      currency code, unit word or duration unit, when stated
 * @param durationMonths set only when a duration converts to months exactly
 */
public record FactResponse(
		long id,
		long chunkId,
		LocationType locationType,
		String locationLabel,
		FactCategory category,
		String entity,
		String attribute,
		String attributeKey,
		String qualifier,
		String valueText,
		FactValueType valueType,
		BigDecimal valueNumber,
		String valueUnit,
		LocalDate valueDate,
		BigDecimal durationMonths,
		String quote,
		FactSource source,
		FactStatus status) {

	/** Expects the chunk to be loaded (see {@code FactRepository.findByDocumentIdWithChunk}). */
	public static FactResponse from(Fact fact) {
		FactValue value = fact.getValue();
		return new FactResponse(fact.getId(), fact.getChunk().getId(), fact.getChunk().getLocationType(),
				fact.getChunk().getLocationLabel(), fact.getCategory(), fact.getEntity(), fact.getAttribute(),
				fact.getAttributeKey(), fact.getQualifier(), value.text(), value.type(), plain(value.number()),
				value.unit(), value.date(), plain(value.durationMonths()), fact.getQuote(), fact.getSource(),
				fact.getStatus());
	}

	/**
	 * Without the column's trailing zeros (12100000.000000 → 12100000), and never in exponent form (which
	 * stripTrailingZeros alone gives, 1.21E+7), so JSON shows 12100000.
	 */
	private static BigDecimal plain(BigDecimal value) {
		if (value == null) {
			return null;
		}
		BigDecimal stripped = value.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}
}
