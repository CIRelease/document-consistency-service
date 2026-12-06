package com.manish.consistency.service.fact;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

import com.manish.consistency.model.fact.Fact;

/**
 * Turns an attribute ("Annual Revenue", "annual-revenue", "the annual revenue") into its lookup key
 * ("annual revenue"), so comparable facts can be found by equality. Generic rules only. Pure logic.
 */
public final class AttributeKeys {

	private static final Pattern MARKS = Pattern.compile("\\p{M}+");
	private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]+");
	private static final Pattern LEADING_ARTICLE = Pattern.compile("^(the|a|an) ");

	private AttributeKeys() {
	}

	/** Lower case, accents removed, every run of other characters a single space, no leading article. */
	public static String of(String attribute) {
		String key = Normalizer.normalize(attribute == null ? "" : attribute, Normalizer.Form.NFKD);
		key = MARKS.matcher(key).replaceAll("");
		key = NON_ALPHANUMERIC.matcher(key.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
		key = LEADING_ARTICLE.matcher(key).replaceFirst("");
		return key.length() <= Fact.MAX_LABEL_LENGTH ? key : key.substring(0, Fact.MAX_LABEL_LENGTH).strip();
	}
}
