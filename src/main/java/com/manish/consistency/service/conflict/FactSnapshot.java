package com.manish.consistency.service.conflict;

import java.util.Objects;
import java.util.Set;

import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValue;

/**
 * A detached copy of what conflict detection needs from a fact: what it is about, its value, its location and its
 * content words. Lets the rules, the selection and the judge work without the database.
 *
 * @param documentFilename the original filename of the fact's document
 * @param terms            the fact's content words (see {@link FactTerms})
 */
public record FactSnapshot(long id, long documentId, String documentFilename, FactSource source,
		String locationLabel, String entity, String attribute, String qualifier, FactValue value, String quote,
		Set<String> terms) {

	public FactSnapshot {
		Objects.requireNonNull(documentFilename, "documentFilename");
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(locationLabel, "locationLabel");
		Objects.requireNonNull(entity, "entity");
		Objects.requireNonNull(attribute, "attribute");
		Objects.requireNonNull(value, "value");
		Objects.requireNonNull(quote, "quote");
		terms = Set.copyOf(terms);
	}

	/** Expects the fact's chunk and document to be loaded. */
	public static FactSnapshot from(Fact fact, Set<String> terms) {
		return new FactSnapshot(fact.getId(), fact.getDocument().getId(), fact.getDocument().getOriginalFilename(),
				fact.getSource(), fact.getChunk().getLocationLabel(), fact.getEntity(), fact.getAttribute(),
				fact.getQualifier(), fact.getValue(), fact.getQuote(), terms);
	}

	/** Never includes values, quotes or labels, which are document content. */
	@Override
	public String toString() {
		return "FactSnapshot[id=" + id + ", documentId=" + documentId + ", type=" + value.type() + ", source=" + source
				+ ", terms=" + terms.size() + "]";
	}
}
