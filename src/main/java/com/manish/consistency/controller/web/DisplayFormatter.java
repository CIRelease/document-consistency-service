package com.manish.consistency.controller.web;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.FactResponse;
import org.springframework.stereotype.Component;

/**
 * Formatting helpers for templates, used as {@code ${@display.time(...)}}. Times are stored in UTC and shown in
 * the configured display time zone.
 */
@Component("display")
public class DisplayFormatter {

	private final DateTimeFormatter timeFormatter;

	public DisplayFormatter(AppProperties properties) {
		this.timeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.UK)
				.withZone(ZoneId.of(properties.web().displayTimeZone()));
	}

	/** For example "5 Dec 2026, 13:09"; empty for {@code null}. */
	public String time(Instant instant) {
		return instant == null ? "" : timeFormatter.format(instant);
	}

	/** The exact UTC instant, for tooltips; empty for {@code null}. */
	public String utc(Instant instant) {
		return instant == null ? "" : DateTimeFormatter.ISO_INSTANT.format(instant);
	}

	/**
	 * A fact's normalised value, shown under the value as written: "14,200,000 EUR", "35 GBP/day", "12.5%",
	 * "2026-03-31", "24 months", "1 month", "30 days". Empty for TEXT values.
	 */
	public String normalisedValue(FactResponse fact) {
		return switch (fact.valueType()) {
			case MONEY, NUMBER -> fact.valueNumber() == null ? ""
					: (number(fact.valueNumber()) + (fact.valueUnit() == null ? "" : " " + fact.valueUnit()));
			case PERCENT -> fact.valueNumber() == null ? "" : number(fact.valueNumber()) + "%";
			case DATE -> fact.valueDate() == null ? "" : fact.valueDate().toString();
			case DURATION -> fact.durationMonths() != null
					? quantity(fact.durationMonths(), "months")
					: fact.valueNumber() == null || fact.valueUnit() == null ? ""
							: quantity(fact.valueNumber(), fact.valueUnit().toLowerCase(Locale.UK).replace('_', ' '));
			case TEXT -> "";
		};
	}

	/**
	 * A conflict's decision in words: "Kept the new fact (replaces the existing one)", "Kept the existing fact",
	 * "Kept £30 per day (Appendix B · row 2)", "Both valid", "Not a conflict". Empty while undecided.
	 */
	public String resolution(ConflictResponse conflict) {
		if (conflict.resolution() == null) {
			return "";
		}
		return switch (conflict.resolution()) {
			case KEEP_NEW -> "Kept the new fact (replaces the existing one)";
			case KEEP_EXISTING -> "Kept the existing fact";
			case KEEP_THIS -> {
				FactResponse kept = conflict.fact().fact().id() == conflict.resolutionFactId()
						? conflict.fact().fact()
						: conflict.otherFact().fact();
				yield "Kept " + kept.valueText() + " (" + kept.locationLabel() + ")";
			}
			case BOTH_VALID -> "Both valid";
			case NOT_A_CONFLICT -> "Not a conflict";
		};
	}

	/** "Contradiction", "Legitimate update", "Not a conflict", "Ambiguous". */
	public String category(ConflictResponse conflict) {
		String words = conflict.proposedCategory().name().replace('_', ' ').toLowerCase(Locale.UK);
		return Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}

	/** "1 fact", "3 facts": a count with its noun, made plural when needed. */
	public String count(long n, String singular, String plural) {
		return n + " " + (n == 1 ? singular : plural);
	}

	/** "1 month", "18 months", "1 working day": the plural unit made singular for exactly one. */
	private static String quantity(BigDecimal value, String pluralUnit) {
		String unit = value.compareTo(BigDecimal.ONE) == 0 && pluralUnit.endsWith("s")
				? pluralUnit.substring(0, pluralUnit.length() - 1)
				: pluralUnit;
		return number(value) + " " + unit;
	}

	private static String number(BigDecimal value) {
		DecimalFormat format = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.UK));
		return format.format(value);
	}

	/** For example "512 B", "12.3 KB", "4.0 MB". */
	public String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(Locale.UK, "%.1f KB", bytes / 1024.0);
		}
		return String.format(Locale.UK, "%.1f MB", bytes / (1024.0 * 1024.0));
	}
}
