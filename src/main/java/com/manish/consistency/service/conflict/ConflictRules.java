package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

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
		/** Both quotes are the same sentence once case, whitespace and punctuation are ignored: a sentence repeated
		 * in another document, or two facts taken from one sentence, cannot contradict each other. */
		SAME_SENTENCE,
		/** Both values were parsed, into different types (for example MONEY and PERCENT). A TEXT value is one the
		 * code could not parse, so it says nothing about comparability and goes to the judge. */
		VALUE_TYPE,
		/** Both qualifiers name a dated period or as-at date ("FY2025", "as at 31 March 2026"), and they differ.
		 * A qualifier with no date ("each holiday year") or one giving when a value takes effect ("from 1 April
		 * 2026") does not rule the pair out: a value that applies from a date is how a change is announced. Two
		 * spreadsheet cells with different column headers are always skipped, since the header is part of what
		 * each cell is. */
		QUALIFIER,
		/** Both amounts state a currency, and they differ. */
		CURRENCY,
		/** Both amounts are rates and their bases differ (per day and per night). An amount with no stated basis is
		 * still compared, because the basis is often written elsewhere in the sentence. */
		RATE_BASIS,
		/** The same normalised value with the same bound: the facts agree. */
		SAME_VALUE
	}

	private static final Pattern MARKS = Pattern.compile("\\p{M}+");
	private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]+");
	/**
	 * A year from 1900 to 2099, a financial-year label (FY25, FY 2025, FY-2025/26) or a month with a two-digit year
	 * (Sep-25, Sept '25, Mar 26).
	 */
	private static final Pattern DATED = Pattern.compile("(?<!\\d)(?:19|20)\\d{2}(?!\\d)|\\bFY\\s*-?\\s*\\d{2}"
			+ "|\\b(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?"
			+ "|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?[\\s\\-/']*\\d{2}(?!\\d)",
			Pattern.CASE_INSENSITIVE);
	/** Words that give when a value takes effect rather than the period it describes. */
	private static final Pattern EFFECTIVE_FROM = Pattern.compile(
			"\\b(?:from|effective|starting|commencing|beginning|onwards)\\b", Pattern.CASE_INSENSITIVE);

	private ConflictRules() {
	}

	/** The reason to skip the pair, or empty if it should be judged. */
	public static Optional<SkipReason> skip(FactSnapshot a, FactSnapshot b) {
		if (a.source() == FactSource.SPREADSHEET && b.source() == FactSource.SPREADSHEET
				&& a.documentId() == b.documentId() && a.entity().equals(b.entity())) {
			return Optional.of(SkipReason.SAME_SHEET);
		}
		if (sameSentence(a.quote(), b.quote())) {
			return Optional.of(SkipReason.SAME_SENTENCE);
		}
		FactValue x = a.value();
		FactValue y = b.value();
		if (x.type() != y.type() && x.type() != FactValueType.TEXT && y.type() != FactValueType.TEXT) {
			return Optional.of(SkipReason.VALUE_TYPE);
		}
		if (differentQualifiers(a, b)) {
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

	/**
	 * Two cells' qualifiers are their column headers, part of what each cell is, so any difference counts. For
	 * anything else both must name a dated period.
	 */
	private static boolean differentQualifiers(FactSnapshot a, FactSnapshot b) {
		if (a.qualifier() == null || b.qualifier() == null
				|| foldQualifier(a.qualifier()).equals(foldQualifier(b.qualifier()))) {
			return false;
		}
		boolean cells = a.source() == FactSource.SPREADSHEET && b.source() == FactSource.SPREADSHEET;
		return cells || (datedPeriod(a.qualifier()) && datedPeriod(b.qualifier()));
	}

	/** Equal quotes once folded; never true for a quote with no words. */
	static boolean sameSentence(String a, String b) {
		String x = foldSentence(a);
		return !x.isEmpty() && x.equals(foldSentence(b));
	}

	/** Lower case, accents removed, every run of punctuation and whitespace a single space. Not truncated. */
	static String foldSentence(String quote) {
		String folded = Normalizer.normalize(quote == null ? "" : quote, Normalizer.Form.NFKD);
		folded = MARKS.matcher(folded).replaceAll("").toLowerCase(Locale.ROOT);
		return NON_ALPHANUMERIC.matcher(folded).replaceAll(" ").strip();
	}

	/**
	 * A qualifier that names a dated period or as-at date (it contains a year, or a financial-year label such as
	 * "FY26"), and does not say from when a value applies.
	 */
	static boolean datedPeriod(String qualifier) {
		return qualifier != null && DATED.matcher(qualifier).find() && !EFFECTIVE_FROM.matcher(qualifier).find();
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
