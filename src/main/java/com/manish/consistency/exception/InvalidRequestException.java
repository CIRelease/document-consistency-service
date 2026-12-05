package com.manish.consistency.exception;

/**
 * Thrown when a request is well-formed but its content is not acceptable (HTTP 400).
 */
public class InvalidRequestException extends RuntimeException {

	public InvalidRequestException(String message) {
		super(message);
	}
}
