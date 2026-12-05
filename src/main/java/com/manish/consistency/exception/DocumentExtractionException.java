package com.manish.consistency.exception;

/**
 * Thrown when a document's text cannot be extracted because of the file itself (encrypted, corrupt, no text).
 * The message is a short reason shown to analysts as the document's failure reason. Not an HTTP error: extraction
 * runs in the background.
 */
public class DocumentExtractionException extends RuntimeException {

	public DocumentExtractionException(String reason) {
		super(reason);
	}

	public DocumentExtractionException(String reason, Throwable cause) {
		super(reason, cause);
	}
}
