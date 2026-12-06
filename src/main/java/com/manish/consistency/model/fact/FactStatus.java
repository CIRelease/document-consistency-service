package com.manish.consistency.model.fact;

/**
 * Lifecycle of a fact. Facts are never deleted; older statements change status instead.
 */
public enum FactStatus {
	/** Extracted from a document that has not been decided yet. */
	PENDING,
	/** Part of the workspace's current knowledge. */
	CURRENT,
	/** Replaced by a newer statement. */
	SUPERSEDED,
	/** Judged wrong during review. */
	INCORRECT,
	/** From a rejected document; kept for audit, never compared. */
	DISCARDED
}
