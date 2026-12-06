package com.manish.consistency.service.text;

import java.util.List;

import com.manish.consistency.model.document.DocumentChunk;
import com.manish.consistency.model.document.LocationType;

/**
 * A chunk produced by a {@link DocumentTextExtractor}, before it is stored.
 *
 * @param locationLabel human-readable location, at most 255 characters
 * @param heading       heading path or sheet name, at most 500 characters, or {@code null}
 */
public record ExtractedChunk(LocationType locationType, String locationLabel, String heading, String text) {

	private static final String SEPARATOR = " · ";

	/**
	 * Normalises the text of one locatable unit and returns it as one or more chunks with the same location
	 * (more than one only if the text is longer than {@link TextSplitter#MAX_CHUNK_CHARS}). Empty if the text is
	 * blank.
	 */
	public static List<ExtractedChunk> fromUnit(LocationType type, String label, String heading, String text) {
		String storedLabel = truncate(label, DocumentChunk.MAX_LABEL_LENGTH);
		String storedHeading = truncate(heading, DocumentChunk.MAX_HEADING_LENGTH);
		return TextSplitter.split(TextSplitter.normalise(text)).stream()
				.map(part -> new ExtractedChunk(type, storedLabel, storedHeading, part))
				.toList();
	}

	/** The label as {@link #fromUnit} stores it (shortened to fit the column). */
	public static String storedLabel(String label) {
		return truncate(label, DocumentChunk.MAX_LABEL_LENGTH);
	}

	/** "heading · location", shortening the heading so the whole label fits the column. */
	public static String labelWithHeading(String heading, String location) {
		if (heading == null || heading.isBlank()) {
			return truncate(location, DocumentChunk.MAX_LABEL_LENGTH);
		}
		int room = DocumentChunk.MAX_LABEL_LENGTH - SEPARATOR.length() - location.length();
		if (room < 2) {
			return truncate(location, DocumentChunk.MAX_LABEL_LENGTH);
		}
		return truncate(heading, room) + SEPARATOR + location;
	}

	private static String truncate(String value, int max) {
		if (value == null || value.length() <= max) {
			return value;
		}
		return value.substring(0, max - 1) + "…";
	}
}
