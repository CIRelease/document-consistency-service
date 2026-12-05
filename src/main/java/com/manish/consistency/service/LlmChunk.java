package com.manish.consistency.service;

import java.util.Objects;

import com.manish.consistency.model.DocumentChunk;
import com.manish.consistency.model.LocationType;

/**
 * The parts of a chunk that chunk selection needs.
 *
 * @param id   the chunk's id, used to tag it in an LLM batch so facts can be traced back to their location
 * @param type where the chunk comes from
 * @param text the stored chunk text
 */
public record LlmChunk(long id, LocationType type, String text) {

	public LlmChunk {
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(text, "text");
	}

	public static LlmChunk from(DocumentChunk chunk) {
		return new LlmChunk(chunk.getId(), chunk.getLocationType(), chunk.getText());
	}
}
