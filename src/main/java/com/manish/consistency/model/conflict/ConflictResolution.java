package com.manish.consistency.model.conflict;

/**
 * The analyst's decision on a conflict. Recording it changes no fact; the effects apply when the document is
 * accepted.
 */
public enum ConflictResolution {
	/** Against the repository: the new fact wins and the existing one is superseded. */
	KEEP_NEW,
	/** Against the repository: the existing fact stands and the new one is incorrect. */
	KEEP_EXISTING,
	/** Within the document: the chosen fact stands and the other one is incorrect. */
	KEEP_THIS,
	/** Both facts are true (for example they apply to different cases). */
	BOTH_VALID,
	/** The facts do not conflict; both stand. */
	NOT_A_CONFLICT;

	/** Whether the resolution can be used for a conflict of this scope. */
	public boolean allowedFor(ConflictScope scope) {
		return switch (this) {
			case KEEP_NEW, KEEP_EXISTING -> scope == ConflictScope.CROSS_DOCUMENT;
			case KEEP_THIS -> scope == ConflictScope.WITHIN_DOCUMENT;
			case BOTH_VALID, NOT_A_CONFLICT -> true;
		};
	}
}
