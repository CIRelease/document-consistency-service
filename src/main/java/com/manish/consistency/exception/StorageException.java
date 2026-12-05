package com.manish.consistency.exception;

/**
 * Thrown when an uploaded file cannot be stored or read (HTTP 500).
 */
public class StorageException extends RuntimeException {

	public StorageException(String message, Throwable cause) {
		super(message, cause);
	}
}
