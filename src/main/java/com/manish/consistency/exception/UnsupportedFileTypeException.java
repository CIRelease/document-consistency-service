package com.manish.consistency.exception;

/**
 * Thrown when an uploaded file is not a supported format: PDF, DOCX or XLSX (HTTP 415).
 */
public class UnsupportedFileTypeException extends RuntimeException {

	public UnsupportedFileTypeException(String message) {
		super(message);
	}
}
