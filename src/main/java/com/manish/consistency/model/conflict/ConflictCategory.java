package com.manish.consistency.model.conflict;

/**
 * What the judge proposes a pair of facts is. Only a proposal: the analyst makes every final decision.
 */
public enum ConflictCategory {
	/** Both cannot be true at once. */
	CONTRADICTION,
	/** The newer statement replaces the older one (for example a new rate from a later date). */
	LEGITIMATE_UPDATE,
	/** The facts are about different things, or agree. */
	NOT_A_CONFLICT,
	/** Unclear, or the judge could not answer; a person must look. */
	AMBIGUOUS
}
