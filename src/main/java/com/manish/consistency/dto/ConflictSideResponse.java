package com.manish.consistency.dto;

import java.time.Instant;

import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.fact.Fact;

/**
 * One side of a conflict: the fact and the document it comes from.
 *
 * @param documentDecidedAt when that document was accepted or rejected, or {@code null} while undecided
 */
public record ConflictSideResponse(long documentId, String documentFilename, DocumentStatus documentStatus,
		Instant documentDecidedAt, FactResponse fact) {

	/** Expects the fact's chunk and document to be loaded. */
	public static ConflictSideResponse from(Fact fact) {
		Document document = fact.getDocument();
		return new ConflictSideResponse(document.getId(), document.getOriginalFilename(), document.getStatus(),
				document.getDecidedAt(), FactResponse.from(fact));
	}
}
