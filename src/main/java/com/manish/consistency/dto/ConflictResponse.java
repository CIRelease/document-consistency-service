package com.manish.consistency.dto;

import java.math.BigDecimal;
import java.time.Instant;

import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.conflict.DetectionMethod;

/**
 * A pair of facts that may disagree, with the judge's proposal.
 *
 * @param confidence the judge's own estimate from 0 to 1 (not a calibrated probability); {@code null} when the pair
 *                   was not judged
 * @param similarity content-word similarity of the two facts, 0 to 1
 * @param fact       the fact of the document under review
 * @param otherFact  a current fact of another document, or another fact of the same document
 */
public record ConflictResponse(
		long id,
		ConflictScope scope,
		ConflictStatus status,
		ConflictCategory proposedCategory,
		BigDecimal confidence,
		String rationale,
		BigDecimal similarity,
		DetectionMethod detectionMethod,
		Instant createdAt,
		ConflictSideResponse fact,
		ConflictSideResponse otherFact) {

	/** Expects both facts, their chunks and their documents to be loaded. */
	public static ConflictResponse from(Conflict conflict) {
		return new ConflictResponse(conflict.getId(), conflict.getScope(), conflict.getStatus(),
				conflict.getProposedCategory(), conflict.getConfidence(), conflict.getRationale(),
				conflict.getSimilarity(), conflict.getDetectionMethod(), conflict.getCreatedAt(),
				ConflictSideResponse.from(conflict.getFact()), ConflictSideResponse.from(conflict.getOtherFact()));
	}
}
