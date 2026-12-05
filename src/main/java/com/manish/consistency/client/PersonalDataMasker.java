package com.manish.consistency.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces email addresses, UK phone numbers and UK National Insurance numbers with placeholders such as
 * {@code [EMAIL_1]}, and puts the real values back afterwards. Names and other personal data are not detected.
 * <p>
 * Pure and stateless: each {@link #mask} call returns its own {@link Masking}, which numbers placeholders
 * consistently across all the texts given to it.
 */
public final class PersonalDataMasker {

	/** What a placeholder stands for; the name is used in the placeholder text. */
	public enum Kind {
		EMAIL, NINO, PHONE
	}

	private static final Pattern EMAIL = Pattern.compile(
			"(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}(?![A-Za-z0-9-])");

	/**
	 * Two prefix letters from HMRC's allowed sets (excluding BG, GB, KN, NK, NT, TN, ZZ), six digits in optional pairs,
	 * and a suffix letter A–D. Uppercase only.
	 */
	private static final Pattern NINO = Pattern.compile(
			"(?<![A-Za-z0-9])(?!BG|GB|KN|NK|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z]"
					+ " ?\\d{2} ?\\d{2} ?\\d{2} ?[A-D](?![A-Za-z0-9])");

	/**
	 * A candidate UK number: {@code +44} (optionally followed by {@code (0)}), a bracketed area code, or a leading
	 * {@code 0}; then digits separated only by single spaces or hyphens. It must not touch other digits, letters or
	 * number punctuation, so amounts, decimals, dates and reference codes do not match. {@link #isUkPhone} then checks
	 * the digit count and the leading digits.
	 */
	private static final Pattern PHONE = Pattern.compile(
			"(?<![\\w.,/+\\-])"
					+ "(?:\\+44[ -]?(?:\\(0\\)[ -]?)?[1-9](?:[ -]?\\d){8,9}"
					+ "|\\(0\\d{2,4}\\)[ -]?\\d(?:[ -]?\\d){4,8}"
					+ "|0\\d(?:[ -]?\\d){8,9})"
					+ "(?!\\w|[.,/\\-]\\d)");

	private PersonalDataMasker() {
	}

	/** Masks all the given texts with one shared numbering, so a value gets the same placeholder in each. */
	public static Masking mask(String... texts) {
		Map<String, String> placeholderByValue = new LinkedHashMap<>();
		Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
		List<String> masked = new ArrayList<>(texts.length);
		for (String text : texts) {
			String result = replace(text, EMAIL, Kind.EMAIL, placeholderByValue, counts);
			result = replace(result, NINO, Kind.NINO, placeholderByValue, counts);
			result = replace(result, PHONE, Kind.PHONE, placeholderByValue, counts);
			masked.add(result);
		}
		Map<String, String> valueByPlaceholder = new HashMap<>();
		placeholderByValue.forEach((value, placeholder) -> valueByPlaceholder.put(placeholder, value));
		return new Masking(List.copyOf(masked), Collections.unmodifiableMap(valueByPlaceholder),
				Collections.unmodifiableMap(counts));
	}

	private static String replace(String text, Pattern pattern, Kind kind, Map<String, String> placeholderByValue,
			Map<Kind, Integer> counts) {
		if (text == null || text.isEmpty()) {
			return text;
		}
		Matcher matcher = pattern.matcher(text);
		StringBuilder out = new StringBuilder(text.length());
		while (matcher.find()) {
			String value = matcher.group();
			if (kind == Kind.PHONE && !isUkPhone(value)) {
				matcher.appendReplacement(out, Matcher.quoteReplacement(value));
				continue;
			}
			String placeholder = placeholderByValue.computeIfAbsent(value, v -> {
				int next = counts.merge(kind, 1, Integer::sum);
				return "[" + kind.name() + "_" + next + "]";
			});
			matcher.appendReplacement(out, Matcher.quoteReplacement(placeholder));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	/** 10 or 11 digits in national form (leading 0), and a valid second digit (UK numbers never start 04 or 06). */
	static boolean isUkPhone(String candidate) {
		String digits = candidate.replaceAll("\\D", "");
		String national;
		if (candidate.startsWith("+44")) {
			String rest = digits.substring(2);
			national = rest.startsWith("0") ? rest : "0" + rest;
		}
		else {
			national = digits;
		}
		if (national.length() < 10 || national.length() > 11 || national.charAt(0) != '0') {
			return false;
		}
		return "1235789".indexOf(national.charAt(1)) >= 0;
	}

	/**
	 * The result of masking.
	 *
	 * @param texts              the masked texts, in the order given
	 * @param valueByPlaceholder the real value behind each placeholder
	 * @param counts             distinct values masked, per kind
	 */
	public record Masking(List<String> texts, Map<String, String> valueByPlaceholder, Map<Kind, Integer> counts) {

		/** Replaces every placeholder in the text with its real value. */
		public String restore(String text) {
			String result = text;
			for (Map.Entry<String, String> entry : valueByPlaceholder.entrySet()) {
				result = result.replace(entry.getKey(), entry.getValue());
			}
			return result;
		}

		public int count(Kind kind) {
			return counts.getOrDefault(kind, 0);
		}

		public int total() {
			return valueByPlaceholder.size();
		}

		/** Counts only, never the values. */
		@Override
		public String toString() {
			return "Masking[counts=" + counts + "]";
		}
	}
}
