package com.manish.consistency.service.fact;

import java.util.Optional;

/**
 * Finds a quote in a chunk's text, tolerating the differences a faithful copy can still have: runs of whitespace
 * (including line breaks and non-breaking spaces), curly versus straight quotation marks and apostrophes, and
 * dash variants. Letters, digits and other punctuation must match exactly (case-sensitive).
 * <p>
 * Returns the matching span of the <em>original</em> chunk text, so the stored quote is always the document's own
 * wording, never the model's copy of it. Pure logic.
 */
public final class QuoteMatcher {

	private QuoteMatcher() {
	}

	/** The span of {@code text} that matches {@code quote}, or empty if the quote does not occur in it. */
	public static Optional<String> find(String text, String quote) {
		if (text == null || quote == null) {
			return Optional.empty();
		}
		Normalised needle = normalise(quote);
		if (needle.text().isEmpty()) {
			return Optional.empty();
		}
		Normalised haystack = normalise(text);
		int start = haystack.text().indexOf(needle.text());
		if (start < 0) {
			return Optional.empty();
		}
		int end = start + needle.text().length() - 1;
		return Optional.of(text.substring(haystack.offsets()[start], haystack.offsets()[end] + 1));
	}

	/** Whether {@code quote} occurs in {@code text} under the same tolerance as {@link #find}. */
	public static boolean contains(String text, String quote) {
		return find(text, quote).isPresent();
	}

	/** The comparison form of a text: folded characters, single spaces, trimmed. */
	static String fold(String text) {
		return normalise(text).text();
	}

	/**
	 * Folds the text and records, for every character of the result, the index of the original character it came
	 * from (for a collapsed whitespace run, its first character).
	 */
	private static Normalised normalise(String text) {
		StringBuilder out = new StringBuilder(text.length());
		int[] offsets = new int[text.length()];
		boolean pendingSpace = false;
		int spaceOffset = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (isSpace(c)) {
				if (!pendingSpace) {
					pendingSpace = true;
					spaceOffset = i;
				}
				continue;
			}
			if (pendingSpace && !out.isEmpty()) {
				offsets[out.length()] = spaceOffset;
				out.append(' ');
			}
			pendingSpace = false;
			offsets[out.length()] = i;
			out.append(foldChar(c));
		}
		return new Normalised(out.toString(), offsets);
	}

	private static boolean isSpace(char c) {
		return Character.isWhitespace(c) || c == ' ' || c == ' ' || c == ' ';
	}

	private static char foldChar(char c) {
		return switch (c) {
			case '“', '”', '„', '‟', '″', '«', '»' -> '"';
			case '‘', '’', '‚', '‛', '′' -> '\'';
			case '‐', '‑', '‒', '–', '—', '―', '−' -> '-';
			default -> c;
		};
	}

	private record Normalised(String text, int[] offsets) {
	}
}
