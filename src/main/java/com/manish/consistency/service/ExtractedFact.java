package com.manish.consistency.service;

import java.util.Objects;

import com.manish.consistency.model.FactCategory;
import com.manish.consistency.model.FactSource;
import com.manish.consistency.model.FactValue;

/**
 * A checked fact, ready to be stored.
 *
 * @param chunkId      the chunk the fact was found in
 * @param attributeKey lookup form of the attribute (see {@link AttributeKeys})
 * @param qualifier    period or as-at date, or {@code null}
 * @param quote        the exact span of the chunk's text that states the fact
 */
public record ExtractedFact(long chunkId, FactCategory category, String entity, String attribute,
		String attributeKey, String qualifier, FactValue value, String quote, FactSource source) {

	public ExtractedFact {
		Objects.requireNonNull(category, "category");
		Objects.requireNonNull(entity, "entity");
		Objects.requireNonNull(attribute, "attribute");
		Objects.requireNonNull(attributeKey, "attributeKey");
		Objects.requireNonNull(value, "value");
		Objects.requireNonNull(quote, "quote");
		Objects.requireNonNull(source, "source");
	}

	/** Never includes values or quotes, which are document content. */
	@Override
	public String toString() {
		return "ExtractedFact[chunkId=" + chunkId + ", category=" + category + ", type=" + value.type() + ", source="
				+ source + "]";
	}
}
