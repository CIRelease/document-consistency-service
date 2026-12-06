package com.manish.consistency.service.conflict;

import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.fact.ValueNormaliser;

/**
 * Builds {@link FactSnapshot}s for unit tests of conflict detection. Values are parsed by the real
 * {@link ValueNormaliser} and terms by the real {@link FactTerms}, so tests exercise the same normalisation as
 * production.
 */
final class Snapshots {

	static final long DOCUMENT = 100;
	static final long OTHER_DOCUMENT = 200;

	private Snapshots() {
	}

	/** A prose fact of the document under review. */
	static FactSnapshot fact(long id, String entity, String attribute, String qualifier, String valueText,
			FactValueType type) {
		return fact(id, DOCUMENT, FactSource.LLM, entity, attribute, qualifier, valueText, type);
	}

	/** A prose fact of another document (a CURRENT fact in the repository). */
	static FactSnapshot current(long id, String entity, String attribute, String qualifier, String valueText,
			FactValueType type) {
		return fact(id, OTHER_DOCUMENT, FactSource.LLM, entity, attribute, qualifier, valueText, type);
	}

	/** A spreadsheet cell of the document under review: entity is the sheet name. */
	static FactSnapshot cell(long id, String sheet, String rowLabel, String column, String valueText,
			FactValueType type) {
		return fact(id, DOCUMENT, FactSource.SPREADSHEET, sheet, rowLabel, column, valueText, type);
	}

	static FactSnapshot fact(long id, long documentId, FactSource source, String entity, String attribute,
			String qualifier, String valueText, FactValueType type) {
		FactValue value = ValueNormaliser.normalise(valueText, type);
		// The id keeps every fact's quote distinct, so only tests that mean to share a sentence do.
		return new FactSnapshot(id, documentId, "doc-" + documentId + ".docx", source, "Body · ¶1", entity, attribute,
				qualifier, value, "Clause " + id + ": " + entity + " " + attribute + " is " + valueText + ".",
				FactTerms.of(entity, attribute));
	}

	/** The same fact quoting a different sentence. */
	static FactSnapshot withQuote(FactSnapshot fact, String quote) {
		return new FactSnapshot(fact.id(), fact.documentId(), fact.documentFilename(), fact.source(),
				fact.locationLabel(), fact.entity(), fact.attribute(), fact.qualifier(), fact.value(), quote,
				fact.terms());
	}
}
