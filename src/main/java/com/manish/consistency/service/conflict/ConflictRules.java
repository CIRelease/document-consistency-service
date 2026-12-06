package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.fact.AttributeKeys;
import com.manish.consistency.service.fact.ValueNormaliser;

/**
 * Decides in code, before any LLM call, which candidate pairs need no judgement. A pair is skipped when the facts
 * agree or when they cannot be compared; everything else goes to the judge. The first matching rule gives the
 * reason. Pure logic.
 */
public final class ConflictRules {

	/** Why a candidate pair was not sent to the judge. */
	public enum SkipReason {
		/** Two cells of the same sheet: the spreadsheet extractor never gives two cells the same attribute and
		 * qualifier, so they are different facts by construction. */
		SAME_SHEET,
		/** The values are of different types (for example MONEY and TEXT). */
		VALUE_TYPE,
		/** Both facts state a qualifier (period or as-at date), and they differ. */
		QUALIFIER,
		/** Both amounts state a currency, and they differ. */
		CURRENCY,
		/** Both amounts are rates and their bases differ (per day and per night). An amount with no stated basis is
		 * still compared, because the basis is often written elsewhere in the sentence. */
		RATE_BASIS,
		/** The same normalised value with the same bound: the facts agree. */
		SAME_VALUE
	}

	private ConflictRules() {
	}

	/** The reason to skip the pair, or empty if it should be judged. */
	public static Optional<SkipReason> skip(FactSnapshot a, FactSnapshot b) {
		if (a.source() == FactSource.SPREADSHEET && b.source() == FactSource.SPREADSHEET
				&& a.documentId() == b.documentId() && a.entity().equals(b.entity())) {
			return Optional.of(SkipReason.SAME_SHEET);
		}
		FactValue x = a.value();
		FactValue y = b.value();
		if (x.type() != y.type()) {
			return Optional.of(SkipReason.VALUE_TYPE);
		}
		if (a.qualifier() != null && b.qualifier() != null
				&& !foldQualifier(a.qualifier()).equals(foldQualifier(b.qualifier()))) {
			return Optional.of(SkipReason.QUALIFIER);
		}
		if (x.type() == FactValueType.MONEY) {
			String currencyX = currency(x.unit());
			String currencyY = currency(y.unit());
			if (currencyX != null && currencyY != null && !currencyX.equals(currencyY)) {
				return Optional.of(SkipReason.CURRENCY);
			}
			String basisX = basis(x.unit());
			String basisY = basis(y.unit());
			if (basisX != null && basisY != null && !basisX.equals(basisY)) {
				return Optional.of(SkipReason.RATE_BASIS);
			}
		}
		if (sameValue(x, y) && ValueNormaliser.bound(x.text()) == ValueNormaliser.bound(y.text())) {
			return Optional.of(SkipReason.SAME_VALUE);
		}
		return Optional.empty();
	}

	/** Equal normalised values of the same type; the bound is checked separately. */
	static boolean sameValue(FactValue x, FactValue y) {
		return switch (x.type()) {
			case MONEY, PERCENT, NUMBER -> equalNumbers(x.number(), y.number());
			case DATE -> x.date() != null && x.date().equals(y.date());
			case DURATION -> x.durationMonths() != null && y.durationMonths() != null
					? x.durationMonths().compareTo(y.durationMonths()) == 0
					: equalNumbers(x.number(), y.number()) && Objects.equals(x.unit(), y.unit());
			case TEXT -> AttributeKeys.of(x.text()).equals(AttributeKeys.of(y.text()));
		};
	}

	private static boolean equalNumbers(BigDecimal x, BigDecimal y) {
		return x != null && y != null && x.compareTo(y) == 0;
	}

	/** "FY 2025", "fy2025" and "FY-2025" are the same qualifier. */
	static String foldQualifier(String qualifier) {
		return AttributeKeys.of(qualifier).replace(" ", "");
	}

	/** "GBP/day" → GBP, "GBP" → GBP, "/day" → null. */
	private static String currency(String unit) {
		if (unit == null) {
			return null;
		}
		int slash = unit.indexOf('/');
		String code = slash < 0 ? unit : unit.substring(0, slash);
		return code.isEmpty() ? null : code;
	}

	/** "GBP/day" → day, "GBP" → null. */
	private static String basis(String unit) {
		if (unit == null) {
			return null;
		}
		int slash = unit.indexOf('/');
		return slash < 0 ? null : unit.substring(slash + 1);
	}
}
