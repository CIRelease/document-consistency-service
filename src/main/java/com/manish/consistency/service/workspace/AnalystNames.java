package com.manish.consistency.service.workspace;

import com.manish.consistency.exception.InvalidRequestException;

/**
 * Validation of the analyst's self-declared name (identification only, not authentication).
 */
public final class AnalystNames {

	public static final int MIN_LENGTH = 2;
	public static final int MAX_LENGTH = 60;

	private AnalystNames() {
	}

	/**
	 * Trims the name and collapses internal whitespace.
	 *
	 * @throws InvalidRequestException if the result is not 2 to 60 characters or contains control characters
	 */
	public static String normalise(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new InvalidRequestException("Enter your name.");
		}
		String name = raw.strip().replaceAll("\\s+", " ");
		if (name.chars().anyMatch(Character::isISOControl)) {
			throw new InvalidRequestException("The name contains characters that are not allowed.");
		}
		if (name.length() < MIN_LENGTH || name.length() > MAX_LENGTH) {
			throw new InvalidRequestException(
					"The name must be between " + MIN_LENGTH + " and " + MAX_LENGTH + " characters.");
		}
		return name;
	}
}
