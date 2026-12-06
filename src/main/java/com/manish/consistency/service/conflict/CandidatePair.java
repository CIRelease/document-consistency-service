package com.manish.consistency.service.conflict;

import java.util.Objects;

import com.manish.consistency.model.conflict.ConflictScope;

/**
 * Two facts that may disagree and need the judge.
 *
 * @param fact       a fact of the document under review (for a within-document pair, the one with the lower id)
 * @param other      a CURRENT fact of another document, or another fact of the same document
 * @param similarity content-word similarity, 0 to 1 (see {@link FactTerms#similarity})
 */
public record CandidatePair(FactSnapshot fact, FactSnapshot other, ConflictScope scope, double similarity) {

	public CandidatePair {
		Objects.requireNonNull(fact, "fact");
		Objects.requireNonNull(other, "other");
		Objects.requireNonNull(scope, "scope");
	}

	/** The same key whichever way round the two facts are. */
	static String key(long a, long b) {
		return Math.min(a, b) + ":" + Math.max(a, b);
	}
}
