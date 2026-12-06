package com.manish.consistency.dto;

import com.manish.consistency.model.conflict.ConflictResolution;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The analyst's decision on a conflict.
 *
 * @param factId the fact to keep, required for KEEP_THIS (one of the pair) and not allowed otherwise
 * @param note   optional, at most {@value #MAX_NOTE_LENGTH} characters
 */
public record ResolutionRequest(
		@NotNull ConflictResolution resolution,
		Long factId,
		@Size(max = MAX_NOTE_LENGTH) String note) {

	public static final int MAX_NOTE_LENGTH = 500;
}
