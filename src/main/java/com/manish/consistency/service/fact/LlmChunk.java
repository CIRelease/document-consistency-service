package com.manish.consistency.service.fact;

import java.util.Objects;

import com.manish.consistency.model.document.DocumentChunk;
import com.manish.consistency.model.document.LocationType;

/**
 * The parts of a chunk that chunk selection and fact extraction need.
 *
 * @param id            the chunk's id, used to tag it in an LLM batch so facts can be traced back to their location
 * @param type          where the chunk comes from
 * @param locationLabel human-readable location (e.g. heading path and paragraph number, or page), shown to the
 *                      model as context
 * @param text          the stored chunk text
 */
public record LlmChunk(long id, LocationType type, String locationLabel, String text) {

	public LlmChunk {
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(locationLabel, "locationLabel");
		Objects.requireNonNull(text, "text");
	}

	public static LlmChunk from(DocumentChunk chunk) {
		return new LlmChunk(chunk.getId(), chunk.getLocationType(), chunk.getLocationLabel(), chunk.getText());
	}
}
