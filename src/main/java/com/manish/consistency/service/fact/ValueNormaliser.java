package com.manish.consistency.service.fact;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;

/**
 * Parses a value as written ("€14.2m", "12.5%", "31 March 2026", "every two years") into normalised fields, using
 * BigDecimal throughout. The whole text must be the value: anything else (ranges, several numbers, surrounding
 * words, a month without a day) is kept as {@link FactValueType#TEXT} rather than guessed at. Pure logic; the LLM
 * never does this arithmetic.
 */
public final class ValueNormaliser {

	/** DECIMAL(20,6) in V4__replace_fact_table.sql. */
	private static final int MAX_INTEGER_DIGITS = 14;
	private static final int MAX_SCALE = 6;
	/** DECIMAL(8,2). */
	private static final BigDecimal MAX_DURATION_MONTHS = new BigDecimal("999999.99");

	/** A number with optional thousands separators and decimals: 12, 12.5, 1,250,000, 1,250.75. */
	private static final String NUMBER = "(?<num>\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)";
	private static final String NEGATIVE = "(?<neg>[-\\u2212(])?\\s*";

	/**
	 * An amount, optionally in pence ("45p"), optionally a rate ("£35 per day", "45p per mile"): the word after
	 * "per" becomes the rate basis.
	 */
	private static final Pattern MONEY = Pattern.compile("^" + NEGATIVE
			+ "(?<cur1>£|€|US\\$|\\$|GBP|EUR|USD)?\\s*" + NUMBER + "\\s*"
			+ "(?:(?<scale>thousand|million|billion|trillion|mn|bn|tn|k|m|b)\\b)?\\.?\\s*"
			+ "(?:(?<pence>pence|p)\\b)?\\s*"
			+ "(?<cur2>GBP|EUR|USD|pounds?(?: sterling)?|sterling|euros?|dollars?)?\\s*"
			+ "(?:per\\s+(?<per>\\p{L}+)\\s*)?(?<close>\\))?$",
			Pattern.CASE_INSENSITIVE);

	/**
	 * Bounds in front of a value ("up to £50", "within 30 days", "at least 3%", "above £1m", "≤ £500,000", "> 10%").
	 * Ignored when parsing, but kept in value_text and read back by {@link #bound}, so a bound is never silently
	 * compared as an exact value. Hedges such as "about" are not bounds: such values stay as text.
	 */
	private static final Pattern LEADING_QUALIFIER = Pattern.compile("^(?:(?:up to(?: a maximum of)?|within|"
			+ "at least|at most|no more than|not more than|no less than|not less than|more than|less than|over|under|"
			+ "above|below|exceeding|"
			+ "a maximum of|a minimum of|maximum of|minimum of|maximum|minimum|max\\.?|min\\.?)\\s+"
			+ "|[<>≤≥⩽⩾]=?\\s*)",
			Pattern.CASE_INSENSITIVE);

	/** The direction of a bound in front of a value; {@link #EXACT} when there is none. */
	public enum Bound {
		EXACT, AT_MOST, LESS_THAN, AT_LEAST, MORE_THAN
	}

	private static final BigDecimal PENCE_PER_POUND = BigDecimal.valueOf(100);

	private static final Pattern PERCENT = Pattern.compile("^" + NEGATIVE + NUMBER
			+ "\\s*(?:%|per\\s*cent|percent)\\s*(?<close>\\))?$", Pattern.CASE_INSENSITIVE);

	private static final Pattern PLAIN_NUMBER = Pattern.compile("^" + NEGATIVE + NUMBER
			+ "\\s*(?:(?<scale>thousand|million|billion|bn|k)\\b)?(?:\\s*(?<unit>[\\p{L}×][\\p{L}\\-./ ]{0,30}))?"
			+ "\\s*(?<close>\\))?$", Pattern.CASE_INSENSITIVE);

	private static final Pattern ISO_DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$");
	private static final Pattern NUMERIC_DATE = Pattern.compile("^(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{4})$");
	private static final String WEEKDAY = "(?:(?:mon|tues|wednes|thurs|fri|satur|sun)day,?\\s+)?";
	private static final Pattern DAY_MONTH_YEAR = Pattern.compile("^" + WEEKDAY
			+ "(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?(\\p{L}+)\\.?,?\\s+(\\d{4})$", Pattern.CASE_INSENSITIVE);
	private static final Pattern MONTH_DAY_YEAR = Pattern.compile("^" + WEEKDAY
			+ "(\\p{L}+)\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?,?\\s+(\\d{4})$", Pattern.CASE_INSENSITIVE);

	private static final Pattern DURATION = Pattern.compile("^(?:(?:every|each|within|after|for|over)\\s+)?"
			+ "(?<count>\\d+(?:\\.\\d+)?|[a-z]+(?:-[a-z]+)?)?\\s*-?\\s*"
			+ "(?<kind>calendar\\s+|working\\s+|business\\s+)?"
			+ "(?<unit>days?|weeks?|months?|quarters?|years?)"
			+ "(?:'s?)?(?:\\s+(?:period|term|notice|notice period))?$", Pattern.CASE_INSENSITIVE);

	private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(Map.entry("a", 1), Map.entry("an", 1),
			Map.entry("zero", 0), Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3),
			Map.entry("four", 4), Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7),
			Map.entry("eight", 8), Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11),
			Map.entry("twelve", 12), Map.entry("thirteen", 13), Map.entry("fourteen", 14), Map.entry("fifteen", 15),
			Map.entry("sixteen", 16), Map.entry("seventeen", 17), Map.entry("eighteen", 18),
			Map.entry("nineteen", 19), Map.entry("twenty", 20), Map.entry("twenty-four", 24),
			Map.entry("thirty", 30), Map.entry("sixty", 60), Map.entry("ninety", 90));

	/** Frequency words: count of units, unit, exact months (null when there is none). */
	private static final Map<String, Duration> FREQUENCIES = Map.ofEntries(
			Map.entry("annually", new Duration(1, "YEARS")), Map.entry("annual", new Duration(1, "YEARS")),
			Map.entry("yearly", new Duration(1, "YEARS")), Map.entry("per annum", new Duration(1, "YEARS")),
			Map.entry("once a year", new Duration(1, "YEARS")),
			Map.entry("biennially", new Duration(2, "YEARS")), Map.entry("biennial", new Duration(2, "YEARS")),
			Map.entry("half-yearly", new Duration(6, "MONTHS")), Map.entry("semi-annually", new Duration(6, "MONTHS")),
			Map.entry("six-monthly", new Duration(6, "MONTHS")), Map.entry("twice a year", new Duration(6, "MONTHS")),
			Map.entry("quarterly", new Duration(1, "QUARTERS")), Map.entry("monthly", new Duration(1, "MONTHS")),
			Map.entry("fortnightly", new Duration(2, "WEEKS")), Map.entry("weekly", new Duration(1, "WEEKS")),
			Map.entry("daily", new Duration(1, "DAYS")));

	private static final Map<String, Integer> MONTHS = Map.ofEntries(Map.entry("january", 1), Map.entry("jan", 1),
			Map.entry("february", 2), Map.entry("feb", 2), Map.entry("march", 3), Map.entry("mar", 3),
			Map.entry("april", 4), Map.entry("apr", 4), Map.entry("may", 5), Map.entry("june", 6),
			Map.entry("jun", 6), Map.entry("july", 7), Map.entry("jul", 7), Map.entry("august", 8),
			Map.entry("aug", 8), Map.entry("september", 9), Map.entry("sept", 9), Map.entry("sep", 9),
			Map.entry("october", 10), Map.entry("oct", 10), Map.entry("november", 11), Map.entry("nov", 11),
			Map.entry("december", 12), Map.entry("dec", 12));

	private ValueNormaliser() {
	}

	/**
	 * Normalises a value as the claimed type, or keeps it as TEXT if it does not parse cleanly as that type.
	 *
	 * @param valueText the value as written (trimmed by this method)
	 * @param claimed   the type the LLM (or the spreadsheet rule) gave it
	 */
	public static FactValue normalise(String valueText, FactValueType claimed) {
		String text = valueText == null ? "" : valueText.strip();
		String compact = text.replaceAll("\\s+", " ");
		if (claimed != FactValueType.DATE && claimed != FactValueType.TEXT) {
			compact = LEADING_QUALIFIER.matcher(compact).replaceFirst("");
		}
		Optional<FactValue> parsed = switch (claimed) {
			case MONEY -> money(text, compact);
			case PERCENT -> percent(text, compact);
			case NUMBER -> number(text, compact);
			case DATE -> date(compact).map(date -> new FactValue(FactValueType.DATE, text, null, null, date, null));
			case DURATION -> duration(text, compact);
			case TEXT -> Optional.empty();
		};
		return parsed.orElseGet(() -> FactValue.text(text));
	}

	/** A qualifier that is only a rate basis: "per day", "Per night." */
	private static final Pattern PER_WORD_QUALIFIER = Pattern.compile("^per\\s+(\\p{L}+)\\.?$",
			Pattern.CASE_INSENSITIVE);

	/**
	 * An amount whose rate basis was written outside its value text.
	 *
	 * @param value         the amount with the basis in its unit ("GBP/day")
	 * @param fromQualifier whether the basis came from the qualifier, which then held nothing else
	 */
	public record RecoveredBasis(FactValue value, boolean fromQualifier) {
	}

	/**
	 * Recovers the rate basis of an amount that was given without one: from a qualifier that is exactly
	 * "per &lt;word&gt;", or else from "per &lt;word&gt;" written right after the value in the quote ("£35 per day"
	 * when the value text is "£35"). Empty when the value is not an amount, already has a basis, or neither source
	 * states one.
	 */
	public static Optional<RecoveredBasis> recoverRateBasis(FactValue value, String qualifier, String quote) {
		if (value.type() != FactValueType.MONEY || (value.unit() != null && value.unit().contains("/"))) {
			return Optional.empty();
		}
		if (qualifier != null) {
			Matcher m = PER_WORD_QUALIFIER.matcher(qualifier.strip());
			if (m.matches()) {
				return withBasis(value, m.group(1)).map(v -> new RecoveredBasis(v, true));
			}
		}
		String text = value.text().strip();
		if (quote != null && !text.isEmpty()) {
			// Not inside a longer number: "35" must not match in "135 per day".
			Matcher m = Pattern.compile("(?<![\\d.,])" + Pattern.quote(text) + "\\s+per\\s+(\\p{L}+)",
					Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(quote);
			if (m.find()) {
				return withBasis(value, m.group(1)).map(v -> new RecoveredBasis(v, false));
			}
		}
		return Optional.empty();
	}

	private static Optional<FactValue> withBasis(FactValue value, String per) {
		String unit = rateUnit(value.unit(), per);
		return unit.length() <= Fact.MAX_UNIT_LENGTH
				? Optional.of(new FactValue(value.type(), value.text(), value.number(), unit, value.date(),
						value.durationMonths()))
				: Optional.empty();
	}

	/**
	 * The bound written in front of a value: "up to £1m" is AT_MOST, "above £1m" is MORE_THAN, "£1m" is EXACT. Two
	 * values with the same number but different bounds do not agree.
	 */
	public static Bound bound(String valueText) {
		String compact = valueText == null ? "" : valueText.strip().replaceAll("\\s+", " ");
		Matcher m = LEADING_QUALIFIER.matcher(compact);
		if (!m.lookingAt()) {
			return Bound.EXACT;
		}
		String word = m.group().strip().toLowerCase(Locale.ROOT);
		if (word.endsWith(".")) {
			word = word.substring(0, word.length() - 1);
		}
		return switch (word) {
			case "less than", "under", "below", "<" -> Bound.LESS_THAN;
			case "at least", "no less than", "not less than", "a minimum of", "minimum of", "minimum", "min", "≥", "⩾",
					">=" -> Bound.AT_LEAST;
			case "more than", "over", "above", "exceeding", ">" -> Bound.MORE_THAN;
			// up to, up to a maximum of, within, at most, no more than, maximum, max, ≤, <=, …
			default -> Bound.AT_MOST;
		};
	}

	/**
	 * A number already known exactly (a spreadsheet cell), as MONEY, PERCENT or NUMBER; empty if it does not fit the
	 * column.
	 */
	public static Optional<FactValue> exact(FactValueType type, String valueText, BigDecimal number, String unit) {
		return fits(number)
				? Optional.of(new FactValue(type, valueText, clean(number), unit, null, null))
				: Optional.empty();
	}

	/** Currency code for a symbol, code or word, or null if it is not one. */
	public static String currencyCode(String token) {
		if (token == null) {
			return null;
		}
		String t = token.toLowerCase(Locale.ROOT).strip();
		if (t.equals("£") || t.equals("gbp") || t.startsWith("pound") || t.equals("sterling")) {
			return "GBP";
		}
		if (t.equals("€") || t.equals("eur") || t.startsWith("euro")) {
			return "EUR";
		}
		if (t.equals("$") || t.equals("us$") || t.equals("usd") || t.startsWith("dollar")) {
			return "USD";
		}
		return null;
	}

	/** Multiplier for a scale word or suffix (k, m, bn, thousand, million, …); one for none; null if unknown. */
	public static BigDecimal scale(String token) {
		if (token == null || token.isBlank()) {
			return BigDecimal.ONE;
		}
		return switch (token.toLowerCase(Locale.ROOT)) {
			case "k", "thousand", "000", "'000" -> new BigDecimal("1000");
			case "m", "mn", "million" -> new BigDecimal("1000000");
			case "b", "bn", "billion" -> new BigDecimal("1000000000");
			case "tn", "trillion" -> new BigDecimal("1000000000000");
			default -> null;
		};
	}

	private static Optional<FactValue> money(String text, String compact) {
		Matcher m = MONEY.matcher(compact);
		if (!m.matches() || !bracketsBalanced(m)) {
			return Optional.empty();
		}
		String cur1 = m.group("cur1");
		String cur2 = m.group("cur2");
		boolean pence = m.group("pence") != null;
		if ((cur1 != null && cur2 != null) || (pence && (cur1 != null || cur2 != null || m.group("scale") != null))) {
			return Optional.empty();
		}
		String currency = pence ? "GBP" : currencyCode(cur1 != null ? cur1 : cur2);
		BigDecimal amount = parse(m.group("num")).multiply(scale(m.group("scale")));
		if (pence) {
			amount = amount.divide(PENCE_PER_POUND);
		}
		BigDecimal value = signed(m, amount);
		String unit = rateUnit(currency, m.group("per"));
		return fits(value) && (unit == null || unit.length() <= Fact.MAX_UNIT_LENGTH)
				? Optional.of(new FactValue(FactValueType.MONEY, text, clean(value), unit, null, null))
				: Optional.empty();
	}

	/**
	 * The currency code, or for a rate the code and its basis: "GBP/day", "GBP/mile" ("/day" without a currency).
	 * "per annum" is the same basis as "per year".
	 */
	private static String rateUnit(String currency, String per) {
		if (per == null) {
			return currency;
		}
		String basis = per.toLowerCase(Locale.ROOT);
		if (basis.equals("annum")) {
			basis = "year";
		}
		return (currency == null ? "" : currency) + "/" + basis;
	}

	private static Optional<FactValue> percent(String text, String compact) {
		Matcher m = PERCENT.matcher(compact);
		if (!m.matches() || !bracketsBalanced(m)) {
			return Optional.empty();
		}
		BigDecimal value = signed(m, parse(m.group("num")));
		return fits(value)
				? Optional.of(new FactValue(FactValueType.PERCENT, text, clean(value), null, null, null))
				: Optional.empty();
	}

	private static Optional<FactValue> number(String text, String compact) {
		Matcher m = PLAIN_NUMBER.matcher(compact);
		if (!m.matches() || !bracketsBalanced(m)) {
			return Optional.empty();
		}
		String unit = m.group("unit") == null ? null : m.group("unit").strip();
		if (unit != null && (unit.length() > Fact.MAX_UNIT_LENGTH
				|| unit.matches("(?i)per\\s*cent|percent"))) {
			return Optional.empty();
		}
		BigDecimal value = signed(m, parse(m.group("num")).multiply(scale(m.group("scale"))));
		return fits(value)
				? Optional.of(new FactValue(FactValueType.NUMBER, text, clean(value), unit, null, null))
				: Optional.empty();
	}

	private static Optional<LocalDate> date(String compact) {
		try {
			Matcher m = ISO_DATE.matcher(compact);
			if (m.matches()) {
				return Optional.of(LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
						Integer.parseInt(m.group(3))));
			}
			m = NUMERIC_DATE.matcher(compact);
			if (m.matches()) {
				// UK order: day first.
				return Optional.of(LocalDate.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)),
						Integer.parseInt(m.group(1))));
			}
			Matcher dmy = DAY_MONTH_YEAR.matcher(compact);
			if (dmy.matches()) {
				return month(dmy.group(2)).map(month -> LocalDate.of(Integer.parseInt(dmy.group(3)), month,
						Integer.parseInt(dmy.group(1))));
			}
			Matcher mdy = MONTH_DAY_YEAR.matcher(compact);
			if (mdy.matches()) {
				return month(mdy.group(1)).map(month -> LocalDate.of(Integer.parseInt(mdy.group(3)), month,
						Integer.parseInt(mdy.group(2))));
			}
		}
		catch (DateTimeException ex) {
			// For example 31 February: not a real date, so the value stays as text.
		}
		return Optional.empty();
	}

	private static Optional<FactValue> duration(String text, String compact) {
		String lower = compact.toLowerCase(Locale.ROOT);
		Duration frequency = FREQUENCIES.get(lower);
		if (frequency != null) {
			return durationValue(text, BigDecimal.valueOf(frequency.count()), frequency.unit());
		}
		Matcher m = DURATION.matcher(lower);
		if (!m.matches()) {
			return Optional.empty();
		}
		BigDecimal count;
		String countText = m.group("count");
		if (countText == null) {
			count = BigDecimal.ONE;
		}
		else if (Character.isDigit(countText.charAt(0))) {
			count = new BigDecimal(countText);
		}
		else if (NUMBER_WORDS.containsKey(countText)) {
			count = BigDecimal.valueOf(NUMBER_WORDS.get(countText));
		}
		else {
			return Optional.empty();
		}
		String unit = m.group("unit").replaceAll("s$", "").toUpperCase(Locale.ROOT) + "S";
		String kind = m.group("kind") == null ? "" : m.group("kind").strip();
		if (unit.equals("DAYS") && (kind.equals("working") || kind.equals("business"))) {
			unit = "WORKING_DAYS";
		}
		return durationValue(text, count, unit);
	}

	private static Optional<FactValue> durationValue(String text, BigDecimal count, String unit) {
		BigDecimal months = switch (unit) {
			case "MONTHS" -> count;
			case "QUARTERS" -> count.multiply(BigDecimal.valueOf(3));
			case "YEARS" -> count.multiply(BigDecimal.valueOf(12));
			default -> null; // days and weeks do not convert to months exactly
		};
		if (!fits(count) || (months != null && (months.compareTo(MAX_DURATION_MONTHS) > 0
				|| clean(months).scale() > 2))) {
			return Optional.empty();
		}
		return Optional.of(new FactValue(FactValueType.DURATION, text, clean(count), unit, null,
				months == null ? null : clean(months)));
	}

	private static Optional<Integer> month(String name) {
		return Optional.ofNullable(MONTHS.get(name.toLowerCase(Locale.ROOT)));
	}

	private static BigDecimal parse(String number) {
		return new BigDecimal(number.replace(",", ""));
	}

	private static BigDecimal signed(Matcher m, BigDecimal value) {
		return m.group("neg") == null ? value : value.negate();
	}

	/** "(" must be closed and ")" must have been opened; a leading minus has no closing bracket. */
	private static boolean bracketsBalanced(Matcher m) {
		boolean open = "(".equals(m.group("neg"));
		boolean close = m.group("close") != null;
		return open == close;
	}

	/** Whether the value fits DECIMAL(20,6) exactly. */
	private static boolean fits(BigDecimal value) {
		BigDecimal cleaned = clean(value);
		return cleaned.scale() <= MAX_SCALE && cleaned.precision() - cleaned.scale() <= MAX_INTEGER_DIGITS;
	}

	/** Trailing zeros removed, never a negative scale (so 1.25E+6 becomes 1250000). */
	private static BigDecimal clean(BigDecimal value) {
		BigDecimal stripped = value.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	private record Duration(int count, String unit) {
	}
}
