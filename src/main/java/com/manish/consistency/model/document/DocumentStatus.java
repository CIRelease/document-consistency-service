package com.manish.consistency.model.document;

/**
 * Lifecycle of an uploaded document.
 */
public enum DocumentStatus {
	UPLOADED,
	PROCESSING,
	REVIEW_REQUIRED,
	ACCEPTED,
	REJECTED,
	FAILED;

	/** Whether the document still counts as a live copy of its file (not rejected or failed). */
	public boolean isLive() {
		return this != REJECTED && this != FAILED;
	}
}
