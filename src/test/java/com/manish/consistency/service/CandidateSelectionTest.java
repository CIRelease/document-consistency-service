package com.manish.consistency.service;

import static com.manish.consistency.service.Snapshots.DOCUMENT;
import static com.manish.consistency.service.Snapshots.cell;
import static com.manish.consistency.service.Snapshots.current;
import static com.manish.consistency.service.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.manish.consistency.model.ConflictScope;
import com.manish.consistency.model.FactValueType;
import com.manish.consistency.service.ConflictRules.SkipReason;
import org.junit.jupiter.api.Test;

class CandidateSelectionTest {

	private static final double MIN = 0.30;
	private static final int MAX_PER_FACT = 5;

	@Test
	void commonTermsNeedBothTheShareAndTheFloor() {
		Map<String, Integer> frequency = Map.of("debtor", 2000, "ltd", 1500, "acme", 12, "allowance", 12);

		assertThat(CandidateSelection.commonTerms(frequency, 2300, 0.05, 50)).containsExactlyInAnyOrder("debtor",
				"ltd");
		// A small workspace keeps its words: 12 of 100 facts is over 5%, but below the floor of 50.
		assertThat(CandidateSelection.commonTerms(Map.of("allowance", 12), 100, 0.05, 50)).isEmpty();
	}

	@Test
	void withinDocumentMealAllowancePairIsSelected() {
		FactSnapshot daily = fact(1, "Business travel meal allowance", "daily maximum", null, "£35 per day",
				FactValueType.MONEY);
		FactSnapshot rate = fact(2, "Meal allowance (more than 5 hours away)", "rate", null, "£30 per day",
				FactValueType.MONEY);
		FactSnapshot leave = fact(3, "Annual leave", "entitlement", null, "25 days", FactValueType.DURATION);

		CandidateSelection.Result result = select(List.of(daily, rate, leave), Set.of(),
				Map.of(1L, List.of(1L, 2L), 2L, List.of(2L, 1L), 3L, List.of(3L)));

		assertThat(result.pairs()).singleElement().satisfies(pair -> {
			assertThat(pair.fact().id()).isEqualTo(1);
			assertThat(pair.other().id()).isEqualTo(2);
			assertThat(pair.scope()).isEqualTo(ConflictScope.WITHIN_DOCUMENT);
			assertThat(pair.similarity()).isGreaterThanOrEqualTo(MIN);
		});
		assertThat(result.candidates()).isEqualTo(1);
	}

	@Test
	void crossDocumentPairIsSelectedAndUnrelatedFactsAreNot() {
		FactSnapshot newFact = fact(1, "Example Ltd", "notice period", null, "3 months", FactValueType.DURATION);
		FactSnapshot currentFact = current(10, "Example Ltd", "notice period", null, "1 month",
				FactValueType.DURATION);
		FactSnapshot unrelated = current(11, "Company car", "fuel card limit", null, "£150", FactValueType.MONEY);

		CandidateSelection.Result result = select(List.of(newFact), Set.of(), Map.of(1L, List.of(10L, 11L)),
				currentFact, unrelated);

		assertThat(result.pairs()).singleElement().satisfies(pair -> {
			assertThat(pair.other().id()).isEqualTo(10);
			assertThat(pair.scope()).isEqualTo(ConflictScope.CROSS_DOCUMENT);
		});
	}

	@Test
	void commonTermsAreIgnoredWhenScoring() {
		FactSnapshot acme = cell(1, "Debtors", "Acme Ltd", "Mar-26", "12000", FactValueType.NUMBER);
		FactSnapshot beta = current(10, "Debtors", "Beta Ltd", "Mar-26", "9000", FactValueType.NUMBER);

		assertThat(select(List.of(acme), Set.of(), Map.of(1L, List.of(10L)), beta).pairs()).hasSize(1);
		assertThat(select(List.of(acme), Set.of("debtor", "ltd"), Map.of(1L, List.of(10L)), beta).pairs()).isEmpty();
	}

	@Test
	void rulesAreAppliedBeforeTheCap() {
		// Six facts with the same terms but other periods (skipped by rule), then one real candidate.
		FactSnapshot newFact = fact(1, "Example Ltd", "revenue", "FY2026", "£14m", FactValueType.MONEY);
		List<FactSnapshot> others = new ArrayList<>();
		List<Long> shortlist = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			others.add(current(10 + i, "Example Ltd", "revenue", "FY20" + (10 + i), "£" + (5 + i) + "m",
					FactValueType.MONEY));
			shortlist.add(10L + i);
		}
		others.add(current(99, "Example Ltd", "group revenue", "FY2026", "£15m", FactValueType.MONEY));
		shortlist.add(99L);

		CandidateSelection.Result result = select(List.of(newFact), Set.of(), Map.of(1L, shortlist),
				others.toArray(FactSnapshot[]::new));

		assertThat(result.pairs()).extracting(pair -> pair.other().id()).containsExactly(99L);
		assertThat(result.skipped()).containsEntry(SkipReason.QUALIFIER, 6);
		assertThat(result.candidates()).isEqualTo(7);
	}

	@Test
	void keepsTheBestFewPerFact() {
		FactSnapshot newFact = fact(1, "Example Ltd", "staff headcount", null, "250", FactValueType.NUMBER);
		List<FactSnapshot> others = new ArrayList<>();
		List<Long> shortlist = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			others.add(current(10 + i, "Example Ltd", "staff headcount", null, String.valueOf(200 + i),
					FactValueType.NUMBER));
			shortlist.add(10L + i);
		}

		CandidateSelection.Result result = select(List.of(newFact), Set.of(), Map.of(1L, shortlist),
				others.toArray(FactSnapshot[]::new));

		assertThat(result.pairs()).extracting(pair -> pair.other().id()).containsExactly(10L, 11L, 12L, 13L, 14L);
	}

	@Test
	void withinDocumentPairsAreCountedOnce() {
		FactSnapshot a = fact(1, "Example Ltd", "notice period", null, "3 months", FactValueType.DURATION);
		FactSnapshot b = fact(2, "Example Ltd", "notice period", null, "3 months", FactValueType.DURATION);
		FactSnapshot c = fact(3, "Example Ltd", "notice period", null, "1 month", FactValueType.DURATION);

		CandidateSelection.Result result = select(List.of(a, b, c), Set.of(),
				Map.of(1L, List.of(1L, 2L, 3L), 2L, List.of(1L, 2L, 3L), 3L, List.of(1L, 2L, 3L)));

		assertThat(result.candidates()).isEqualTo(3);
		assertThat(result.skipped()).containsEntry(SkipReason.SAME_VALUE, 1);
		assertThat(result.pairs()).extracting(pair -> pair.fact().id() + "-" + pair.other().id())
				.containsExactlyInAnyOrder("1-3", "2-3");
	}

	/** The document facts are in the fact map too, as the finder provides them. */
	private static CandidateSelection.Result select(List<FactSnapshot> documentFacts, Set<String> common,
			Map<Long, List<Long>> shortlist, FactSnapshot... others) {
		Map<Long, FactSnapshot> facts = new HashMap<>();
		documentFacts.forEach(fact -> facts.put(fact.id(), fact));
		for (FactSnapshot other : others) {
			facts.put(other.id(), other);
		}
		return CandidateSelection.select(DOCUMENT, documentFacts, shortlist, facts, common, MIN, MAX_PER_FACT);
	}
}
