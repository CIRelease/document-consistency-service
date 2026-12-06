package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValueType;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/**
 * A cross-document contradiction that used to be missed: a new entitlement stated with a synonym ("annual leave" for
 * "holiday"), a value with trailing words ("plus public holidays") and a different kind of qualifier (an effective
 * date against a period). Each of three filters dropped the pair on its own; now it is selected and, with no rule
 * skipping it, it is among the pairs handed to the judge.
 */
class SynonymEntitlementMissTest {

	private static final double MIN_SIMILARITY = 0.30;

	private final FactSnapshot existing = current(10, "paid holiday", "full-time entitlement", "each holiday year",
			"20 days", FactValueType.DURATION);
	private final FactSnapshot proposed = fact(1, "standard annual leave", "annual leave entitlement",
			"from 1 January 2027", "22 days plus public holidays", FactValueType.DURATION);

	@Test
	void theSimilarityIsStillBelowTheThresholdButTheAttributesShareATerm() {
		assertThat(existing.terms()).containsExactlyInAnyOrder("entitlement", "full", "holiday", "paid", "time");
		assertThat(proposed.terms()).containsExactlyInAnyOrder("annual", "entitlement", "leave", "standard");

		assertThat(FactTerms.similarity(proposed.terms(), existing.terms())).isCloseTo(2.0 / 9, Offset.offset(1e-9))
				.isLessThan(MIN_SIMILARITY);
		assertThat(FactTerms.of(proposed.attribute())).contains("entitlement");
		assertThat(FactTerms.of(existing.attribute())).contains("entitlement");
	}

	@Test
	void thePairIsSelectedForTheJudge() {
		CandidateSelection.Result result = select(proposed, existing);

		assertThat(result.candidates()).isEqualTo(1);
		assertThat(result.skipped()).isEmpty();
		assertThat(result.pairs()).singleElement().satisfies(pair -> {
			assertThat(pair.fact().id()).isEqualTo(proposed.id());
			assertThat(pair.other().id()).isEqualTo(existing.id());
			assertThat(pair.scope()).isEqualTo(ConflictScope.CROSS_DOCUMENT);
			assertThat(pair.similarity()).isCloseTo(2.0 / 9, Offset.offset(1e-9));
		});
	}

	@Test
	void trailingWordsKeepTheValueAsTextWhichNoLongerRulesThePairOut() {
		assertThat(proposed.value().type()).isEqualTo(FactValueType.TEXT);
		assertThat(existing.value().type()).isEqualTo(FactValueType.DURATION);

		assertThat(ConflictRules.skip(proposed, existing)).isEmpty();
	}

	@Test
	void anEffectiveDateAgainstAPeriodNoLongerRulesThePairOut() {
		FactSnapshot parsed = fact(1, "standard annual leave", "annual leave entitlement", "from 1 January 2027",
				"22 days", FactValueType.DURATION);

		assertThat(ConflictRules.skip(parsed, existing)).isEmpty();
	}

	@Test
	void theAttributePathIsForCrossDocumentProseFactsOnly() {
		FactSnapshot sameDocument = fact(11, "paid holiday", "full-time entitlement", "each holiday year", "20 days",
				FactValueType.DURATION);
		FactSnapshot cell = Snapshots.fact(12, Snapshots.OTHER_DOCUMENT, FactSource.SPREADSHEET, "Benefits",
				"Holiday entitlement", "Days", "20", FactValueType.NUMBER);

		assertThat(select(proposed, sameDocument).pairs()).isEmpty();
		assertThat(select(proposed, cell).pairs()).isEmpty();
	}

	private static CandidateSelection.Result select(FactSnapshot fact, FactSnapshot other) {
		return CandidateSelection.select(Snapshots.DOCUMENT, List.of(fact), Map.of(fact.id(), List.of(fact.id(),
				other.id())), Map.of(fact.id(), fact, other.id(), other), Set.of(), Set.of(), MIN_SIMILARITY, 5);
	}
}
