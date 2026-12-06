package com.manish.consistency.service.conflict;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.manish.consistency.service.fact.AttributeKeys;

/**
 * The content words of a fact's entity and attribute, used to find facts that may be about the same thing even
 * when their attribute keys differ ("Business travel meal allowance | daily maximum" and "Meal allowance (more
 * than 5 hours away) | rate" share "meal" and "allowance"). Generic rules only. Pure logic.
 * <ul>
 * <li>Folded like {@link AttributeKeys}: lower case, accents removed, every other character a word break.</li>
 * <li>Generic English function words are dropped, and so are numbers and single characters (numbers are values,
 * not what a fact is about).</li>
 * <li>Simple plurals are folded: policies → policy, hours → hour, but not status or analysis.</li>
 * </ul>
 */
public final class FactTerms {

	/** VARCHAR(64) in V5__fact_terms_and_conflicts.sql. */
	public static final int MAX_TERM_LENGTH = 64;

	private static final Pattern MARKS = Pattern.compile("\\p{M}+");
	private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]+");
	private static final Pattern DIGITS_ONLY = Pattern.compile("\\p{N}+");

	private static final Set<String> STOP_WORDS = Set.of(
			"a", "about", "above", "after", "all", "also", "am", "an", "and", "any", "are", "as", "at", "be", "been",
			"before", "being", "below", "between", "both", "but", "by", "can", "do", "does", "each", "either", "etc",
			"for", "from", "had", "has", "have", "he", "her", "his", "if", "in", "into", "is", "it", "its", "less",
			"may", "more", "most", "must", "no", "nor", "not", "of", "on", "or", "other", "our", "over", "per",
			"same", "shall", "she", "should", "so", "such", "than", "that", "the", "their", "them", "then", "there",
			"these", "they", "this", "those", "to", "under", "up", "upon", "via", "was", "we", "were", "what", "when",
			"where", "which", "who", "whom", "will", "with", "within", "would", "you", "your");

	private FactTerms() {
	}

	/** The distinct terms of an entity and attribute, sorted. */
	public static Set<String> of(String entity, String attribute) {
		Set<String> terms = new TreeSet<>();
		add(terms, entity);
		add(terms, attribute);
		return terms;
	}

	/** The distinct terms of one text (an attribute alone), sorted. */
	public static Set<String> of(String text) {
		Set<String> terms = new TreeSet<>();
		add(terms, text);
		return terms;
	}

	/**
	 * Dice coefficient of two term sets: twice the shared terms over the total, from 0 (nothing shared) to 1 (the
	 * same terms). 0 when either set is empty.
	 */
	public static double similarity(Collection<String> a, Collection<String> b) {
		if (a.isEmpty() || b.isEmpty()) {
			return 0;
		}
		long shared = a.stream().filter(b::contains).count();
		return 2.0 * shared / (a.size() + b.size());
	}

	private static void add(Set<String> terms, String text) {
		if (text == null || text.isBlank()) {
			return;
		}
		String folded = Normalizer.normalize(text, Normalizer.Form.NFKD);
		folded = MARKS.matcher(folded).replaceAll("").toLowerCase(Locale.ROOT);
		for (String word : NON_ALPHANUMERIC.split(folded)) {
			if (word.length() < 2 || STOP_WORDS.contains(word) || DIGITS_ONLY.matcher(word).matches()) {
				continue;
			}
			String term = singular(word);
			terms.add(term.length() <= MAX_TERM_LENGTH ? term : term.substring(0, MAX_TERM_LENGTH));
		}
	}

	/** Folds simple English plurals; leaves short words and words ending in ss, us or is alone. */
	static String singular(String word) {
		if (word.length() > 4 && word.endsWith("ies")) {
			return word.substring(0, word.length() - 3) + "y";
		}
		if (word.endsWith("sses")) {
			return word.substring(0, word.length() - 2);
		}
		if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")
				&& !word.endsWith("is")) {
			return word.substring(0, word.length() - 1);
		}
		return word;
	}
}
