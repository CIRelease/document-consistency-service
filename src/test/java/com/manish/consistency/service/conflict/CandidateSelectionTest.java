package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.DOCUMENT;
import static com.manish.consistency.service.conflict.Snapshots.cell;
import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.conflict.ConflictRules.SkipReason;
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

	@Test
	void documentCommonTermsNeedBothTheShareAndTheFloor() {
		List<FactSnapshot> facts = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			facts.add(fact(i + 1, "Staff handbook", "rule " + (char) ('a' + i), null, "x", FactValueType.TEXT));
		}
		for (int i = 0; i < 34; i++) {
			facts.add(fact(100 + i, "Topic" + (char) ('a' + i % 26) + i, "detail", null, "y", FactValueType.TEXT));
		}

		// "staff", "handbook" and "rule" are in 6 of 40 facts (15%, at least 5); "detail" is in 34.
		assertThat(CandidateSelection.documentCommonTerms(facts, 0.10, 5))
				.containsExactlyInAnyOrder("staff", "handbook", "rule", "detail");
		assertThat(CandidateSelection.documentCommonTerms(facts.subList(0, 4), 0.10, 5)).isEmpty();
	}

	/** Shape 1 of the meal allowance pair: the condition in the entity, the basis in both values. */
	@Test
	void mealAllowanceShapeOneIsSelectedInANoisyDocument() {
		FactSnapshot daily = fact(1, "Business travel meal allowance", "daily maximum", null, "£35 per day",
				FactValueType.MONEY);
		FactSnapshot rate = fact(2, "Meal allowance (more than 5 hours away)", "rate", null, "£30 per day",
				FactValueType.MONEY);

		assertMealPairSelectedAndNoiseDropped(daily, rate);
	}

	/**
	 * Shape 2: the organisation as entity, the basis only in the qualifier ("per day") and not in the value. The
	 * rules compare it (an unknown basis is not a different basis), and the organisation's name, repeated across the
	 * document, is ignored when scoring.
	 */
	@Test
	void mealAllowanceShapeTwoIsSelectedInANoisyDocument() {
		FactSnapshot company = fact(1, "Company", "meal allowance", "per day", "£35", FactValueType.MONEY);
		FactSnapshot rate = fact(2, "Meal allowance (more than 5 hours away)", "rate or limit", null, "£30 per day",
				FactValueType.MONEY);

		assertMealPairSelectedAndNoiseDropped(company, rate);
	}

	@Test
	void documentCommonTermsDoNotApplyToCrossDocumentPairs() {
		FactSnapshot newFact = fact(1, "Staff handbook", "owner", null, "Head of People", FactValueType.TEXT);
		FactSnapshot currentFact = current(10, "Staff handbook", "owner", null, "HR Director", FactValueType.TEXT);

		Map<Long, FactSnapshot> facts = Map.of(1L, newFact, 10L, currentFact);
		CandidateSelection.Result result = CandidateSelection.select(DOCUMENT, List.of(newFact),
				Map.of(1L, List.of(10L)), facts, Set.of(), Set.of("staff", "handbook", "owner"), MIN, MAX_PER_FACT);

		assertThat(result.pairs()).singleElement()
				.satisfies(pair -> assertThat(pair.scope()).isEqualTo(ConflictScope.CROSS_DOCUMENT));
	}

	/**
	 * A document of 40 facts: the meal pair, 8 facts about the document itself, 12 about the organisation and 18
	 * unrelated ones, every fact shortlisted against every other (as SQL would return them). The meal pair must be
	 * selected; no pair of two facts that share only the document's or organisation's name may be.
	 */
	private static void assertMealPairSelectedAndNoiseDropped(FactSnapshot meal, FactSnapshot otherMeal) {
		List<FactSnapshot> facts = new ArrayList<>(List.of(meal, otherMeal));
		String[] handbook = { "owner", "review date", "overtime authorisation", "absence notification",
				"return-to-work discussion", "precedence over contract", "supplier gifts limit", "version" };
		for (int i = 0; i < handbook.length; i++) {
			facts.add(fact(10 + i, "Employee Handbook", handbook[i], null, "statement " + (char) ('a' + i),
					FactValueType.TEXT));
		}
		String[] company = { "holiday year", "pension contribution", "working model", "sick pay", "probation length",
				"bonus timing", "dress code", "parking", "canteen hours", "shutdown publication", "smoking", "lockers" };
		for (int i = 0; i < company.length; i++) {
			facts.add(fact(30 + i, "Company", company[i], null, "rule " + (char) ('a' + i), FactValueType.TEXT));
		}
		String[] topics = { "fire drill", "first aid", "visitor badge", "laptop", "printer", "vehicle", "uniform",
				"training budget", "eye test", "cycle scheme", "volunteering", "jury service", "bereavement",
				"study leave", "referral reward", "payroll cut-off", "expense deadline", "desk booking" };
		for (int i = 0; i < topics.length; i++) {
			facts.add(fact(50 + i, topics[i], "requirement", null, "item " + (char) ('a' + i), FactValueType.TEXT));
		}
		Map<Long, List<Long>> shortlist = new HashMap<>();
		List<Long> all = facts.stream().map(FactSnapshot::id).toList();
		facts.forEach(fact -> shortlist.put(fact.id(), all));
		Map<Long, FactSnapshot> byId = new HashMap<>();
		facts.forEach(fact -> byId.put(fact.id(), fact));
		Set<String> documentCommon = CandidateSelection.documentCommonTerms(facts, 0.10, 5);

		CandidateSelection.Result withCutoff = CandidateSelection.select(DOCUMENT, facts, shortlist, byId, Set.of(),
				documentCommon, MIN, MAX_PER_FACT);
		CandidateSelection.Result withoutCutoff = CandidateSelection.select(DOCUMENT, facts, shortlist, byId,
				Set.of(), Set.of(), MIN, MAX_PER_FACT);

		assertThat(documentCommon).contains("employee", "handbook", "company", "requirement");
		assertThat(withCutoff.pairs()).extracting(pair -> pair.fact().id() + "-" + pair.other().id())
				.containsExactly(meal.id() + "-" + otherMeal.id());
		assertThat(withoutCutoff.pairs()).as("the noise the cutoff removes").hasSizeGreaterThan(20);
	}

	/** The document facts are in the fact map too, as the finder provides them. */
	private static CandidateSelection.Result select(List<FactSnapshot> documentFacts, Set<String> common,
			Map<Long, List<Long>> shortlist, FactSnapshot... others) {
		Map<Long, FactSnapshot> facts = new HashMap<>();
		documentFacts.forEach(fact -> facts.put(fact.id(), fact));
		for (FactSnapshot other : others) {
			facts.put(other.id(), other);
		}
		return CandidateSelection.select(DOCUMENT, documentFacts, shortlist, facts, common, Set.of(), MIN,
				MAX_PER_FACT);
	}
}
