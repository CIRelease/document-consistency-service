package com.manish.consistency.service.text;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalises extracted text and splits text that is too long for one chunk, preferring sentence boundaries.
 */
public final class TextSplitter {

	/** Maximum characters per chunk. */
	public static final int MAX_CHUNK_CHARS = 3000;

	private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
	private static final Pattern HORIZONTAL_SPACE = Pattern.compile("[ \\t\\u00A0]+");
	private static final Pattern SPACE_AROUND_NEWLINE = Pattern.compile(" *\\n *");
	private static final Pattern MANY_NEWLINES = Pattern.compile("\\n{3,}");

	private TextSplitter() {
	}

	/**
	 * Unix line endings, no control characters other than newline, single spaces, at most one blank line in a row,
	 * trimmed.
	 */
	public static String normalise(String text) {
		if (text == null) {
			return "";
		}
		String result = text.replace("\r\n", "\n").replace('\r', '\n');
		result = CONTROL_CHARS.matcher(result).replaceAll("");
		result = HORIZONTAL_SPACE.matcher(result).replaceAll(" ");
		result = SPACE_AROUND_NEWLINE.matcher(result).replaceAll("\n");
		result = MANY_NEWLINES.matcher(result).replaceAll("\n\n");
		return result.strip();
	}

	/** Splits already normalised text into parts of at most {@link #MAX_CHUNK_CHARS} characters. */
	public static List<String> split(String text) {
		return split(text, MAX_CHUNK_CHARS);
	}

	/** Splits already normalised text into parts of at most {@code max} characters, at sentence ends if possible. */
	static List<String> split(String text, int max) {
		List<String> parts = new ArrayList<>();
		if (text == null || text.isBlank()) {
			return parts;
		}
		if (text.length() <= max) {
			parts.add(text);
			return parts;
		}
		BreakIterator sentences = BreakIterator.getSentenceInstance(Locale.UK);
		sentences.setText(text);
		StringBuilder current = new StringBuilder();
		int start = sentences.first();
		for (int end = sentences.next(); end != BreakIterator.DONE; start = end, end = sentences.next()) {
			String sentence = text.substring(start, end);
			if (current.length() + sentence.length() > max) {
				flush(current, parts);
			}
			if (sentence.length() > max) {
				splitLongSentence(sentence, max, parts);
			}
			else {
				current.append(sentence);
			}
		}
		flush(current, parts);
		return parts;
	}

	/** Splits at the last whitespace before the limit, or hard-cuts when there is none. */
	private static void splitLongSentence(String sentence, int max, List<String> parts) {
		String rest = sentence;
		while (rest.length() > max) {
			int cut = lastWhitespace(rest, max);
			if (cut <= 0) {
				cut = max;
			}
			addIfNotBlank(rest.substring(0, cut), parts);
			rest = rest.substring(cut);
		}
		addIfNotBlank(rest, parts);
	}

	private static int lastWhitespace(String text, int max) {
		for (int i = max; i > 0; i--) {
			if (Character.isWhitespace(text.charAt(i))) {
				return i;
			}
		}
		return -1;
	}

	private static void flush(StringBuilder current, List<String> parts) {
		addIfNotBlank(current.toString(), parts);
		current.setLength(0);
	}

	private static void addIfNotBlank(String part, List<String> parts) {
		String stripped = part.strip();
		if (!stripped.isEmpty()) {
			parts.add(stripped);
		}
	}
}
