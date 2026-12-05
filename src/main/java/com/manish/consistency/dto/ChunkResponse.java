package com.manish.consistency.dto;

import com.manish.consistency.model.DocumentChunk;
import com.manish.consistency.model.LocationType;

/**
 * A chunk of a document's text with its location.
 */
public record ChunkResponse(
		long id,
		int seq,
		LocationType locationType,
		String locationLabel,
		String heading,
		String text) {

	public static ChunkResponse from(DocumentChunk chunk) {
		return new ChunkResponse(chunk.getId(), chunk.getSeq(), chunk.getLocationType(), chunk.getLocationLabel(),
				chunk.getHeading(), chunk.getText());
	}
}
