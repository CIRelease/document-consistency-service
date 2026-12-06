package com.manish.consistency.service.fact;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Removes repeated boilerplate sentences from text before it is sent to the LLM. The stored chunks are never changed.
 * <p>
 * A sentence with no digits that repeats within the same document is sent once, at its first occurrence; later
 * copies are removed. The first copy is kept so that a fact stated without digits (for example "training is
 * refreshed annually") is still extracted. Sentences with digits are always kept. Sentences are compared ignoring case
 * and spacing. Text is split into lines first, so headers and footers without a full stop count as their own
 * sentences.
 * <p>
 * A filter remembers what it has seen: create one per document with {@link #forDocument()} and apply it to the
 * document's chunks in document order. Not thread-safe.
 */
public final class BoilerplateFilter {

	private static final Pattern WHITESPACE = Pattern.compile("\\s+");
	private static final Pattern MANY_NEWLINES = Pattern.compile("\\n{3,}");

	private final boolean enabled;
	private final Set<String> seen = new HashSet<>();

	private BoilerplateFilter(boolean enabled) {
		this.enabled = enabled;
	}

	/** A fresh filter for one document. */
	public static BoilerplateFilter forDocument() {
		return new BoilerplateFilter(true);
	}

	/** A filter that removes nothing. */
	public static BoilerplateFilter none() {
		return new BoilerplateFilter(false);
	}

	/**
	 * The text without digit-free sentences already seen earlier in the document (including earlier in this text),
	 * keeping line breaks, and how many sentences were removed.
	 */
	public FilteredText apply(String text) {
		if (!enabled) {
			return new FilteredText(text, 0);
		}
		int removed = 0;
		List<String> lines = new ArrayList<>();
		for (String line : text.split("\n", -1)) {
			StringBuilder kept = new StringBuilder();
			boolean removedFromLine = false;
			for (String sentence : sentences(line)) {
				String key = key(sentence);
				if (isRepeat(key)) {
					removed++;
					removedFromLine = true;
				}
				else {
					kept.append(sentence);
				}
			}
			String result = kept.toString().strip();
			if (!result.isEmpty() || !removedFromLine) {
				lines.add(result);
			}
		}
		if (removed == 0) {
			return new FilteredText(text, 0);
		}
		String joined = MANY_NEWLINES.matcher(String.join("\n", lines)).replaceAll("\n\n").strip();
		return new FilteredText(joined, removed);
	}

	/** True for a digit-free sentence seen before; records first occurrences. */
	private boolean isRepeat(String key) {
		if (key.isEmpty() || key.chars().anyMatch(Character::isDigit)) {
			return false;
		}
		return !seen.add(key);
	}

	/** The sentences of one line, as consecutive pieces that together make up the whole line. */
	static List<String> sentences(String line) {
		List<String> sentences = new ArrayList<>();
		BreakIterator iterator = BreakIterator.getSentenceInstance(Locale.UK);
		iterator.setText(line);
		int start = iterator.first();
		for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
			sentences.add(line.substring(start, end));
		}
		return sentences;
	}

	/** Lower case, single spaces, trimmed. */
	static String key(String sentence) {
		return WHITESPACE.matcher(sentence.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
	}

	/**
	 * @param text             the text that remains
	 * @param sentencesRemoved how many repeated sentences were taken out
	 */
	public record FilteredText(String text, int sentencesRemoved) {
	}
}
