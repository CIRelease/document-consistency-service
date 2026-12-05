package com.manish.consistency.exception;

/**
 * Thrown when a document's facts cannot be extracted (for example the LLM reply stays unreadable after a retry).
 * The message is a short reason shown to analysts as the document's failure reason. Not an HTTP error: extraction
 * runs in the background.
 */
public class FactExtractionException extends RuntimeException {

	public FactExtractionException(String reason) {
		super(reason);
	}

	public FactExtractionException(String reason, Throwable cause) {
		super(reason, cause);
	}
}
