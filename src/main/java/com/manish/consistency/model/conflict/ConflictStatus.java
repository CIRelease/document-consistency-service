package com.manish.consistency.model.conflict;

/**
 * Review state of a conflict.
 */
public enum ConflictStatus {
	/** Waiting for the analyst; blocks acceptance of the document. */
	OPEN,
	/** Judged NOT_A_CONFLICT with enough confidence; visible and re-openable, does not block acceptance. */
	AUTO_DISMISSED,
	/** Decided by the analyst. */
	RESOLVED,
	/** Still open when the document was rejected; no decision was made. */
	CLOSED
}
