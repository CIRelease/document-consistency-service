package com.manish.consistency.dto;

import com.manish.consistency.model.fact.Fact;

/**
 * One side of a conflict: the fact and the document it comes from.
 */
public record ConflictSideResponse(long documentId, String documentFilename, FactResponse fact) {

	/** Expects the fact's chunk and document to be loaded. */
	public static ConflictSideResponse from(Fact fact) {
		return new ConflictSideResponse(fact.getDocument().getId(), fact.getDocument().getOriginalFilename(),
				FactResponse.from(fact));
	}
}
