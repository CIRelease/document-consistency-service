package com.manish.consistency.exception;

/**
 * Thrown when a live document with the same content already exists in the workspace (HTTP 409).
 */
public class DuplicateDocumentException extends InvalidStateException {

	private final Long existingDocumentId;

	/** The existing document is known. */
	public DuplicateDocumentException(long existingDocumentId) {
		super("This file has already been uploaded as document " + existingDocumentId + ".");
		this.existingDocumentId = existingDocumentId;
	}

	/** The database rejected the duplicate (a concurrent upload); the existing document's id is not known. */
	public DuplicateDocumentException() {
		super("This file has already been uploaded.");
		this.existingDocumentId = null;
	}

	/** The existing document's id, or {@code null} if not known. */
	public Long getExistingDocumentId() {
		return existingDocumentId;
	}
}
