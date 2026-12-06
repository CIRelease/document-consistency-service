package com.manish.consistency.model.conflict;

/**
 * Where the other fact of a conflict comes from.
 */
public enum ConflictScope {
	/** Another fact of the same document. */
	WITHIN_DOCUMENT,
	/** A CURRENT fact of another document in the workspace. */
	CROSS_DOCUMENT
}
