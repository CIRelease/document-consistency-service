package com.manish.consistency.service.conflict;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.service.conflict.ConflictRules.SkipReason;

/**
 * Turns shortlisted facts into the pairs the judge should see: scores each pair by content-word similarity
 * (common terms ignored: those common in the workspace for every pair, and also those common in the document for
 * within-document pairs), drops pairs below the threshold (a cross-document pair of prose facts below it is kept if
 * the two attributes share an informative term), applies {@link ConflictRules}, and only then keeps the
 * best few per fact. Applying the rules before the cap matters: otherwise pairs the rules would skip (the same
 * spreadsheet row in other months) could fill every slot and hide a real conflict. Pure logic.
 */
final class CandidateSelection {

	private CandidateSelection() {
	}

	/**
	 * @param candidates   pairs at or above the similarity threshold, or cross-document pairs sharing an informative
	 *                     attribute term, before the rules (distinct pairs)
	 * @param skipped      distinct pairs skipped by a rule, by reason
	 * @param pairs        the pairs to judge, highest similarity first
	 */
	record Result(int candidates, Map<SkipReason, Integer> skipped, List<CandidatePair> pairs) {

		Result {
			skipped = Map.copyOf(skipped);
			pairs = List.copyOf(pairs);
		}

		int skippedTotal() {
			return skipped.values().stream().mapToInt(Integer::intValue).sum();
		}
	}

	/**
	 * Terms too common to be evidence that two facts are about the same thing: those found in more than
	 * {@code share} of the pool's facts and in at least {@code minFacts} facts (sheet names, the organisation's own
	 * name). The absolute floor keeps small workspaces from losing ordinary words.
	 *
	 * @param documentFrequency number of pool facts that have each term
	 */
	static Set<String> commonTerms(Map<String, Integer> documentFrequency, long poolSize, double share,
			int minFacts) {
		return documentFrequency.entrySet().stream()
				.filter(e -> e.getValue() >= minFacts && e.getValue() > share * poolSize)
				.map(Map.Entry::getKey)
				.collect(Collectors.toUnmodifiableSet());
	}

	/**
	 * Terms repeated across the document itself, ignored for within-document pairs only: those in more than
	 * {@code share} of the document's facts and in at least {@code minFacts} of them. A document's subject or its
	 * organisation's name, given as the entity of many facts ("Handbook | owner", "Handbook | review date"), would
	 * otherwise pair every such fact with every other.
	 */
	static Set<String> documentCommonTerms(List<FactSnapshot> documentFacts, double share, int minFacts) {
		Map<String, Integer> frequency = new HashMap<>();
		documentFacts.forEach(fact -> fact.terms().forEach(term -> frequency.merge(term, 1, Integer::sum)));
		return commonTerms(frequency, documentFacts.size(), share, minFacts);
	}

	/** The terms that are not common. */
	static Set<String> informative(Collection<String> terms, Set<String> commonTerms) {
		Set<String> result = new HashSet<>(terms);
		result.removeAll(commonTerms);
		return result;
	}

	/**
	 * @param documentId          the document under review
	 * @param documentFacts       its facts, in document order
	 * @param shortlist           ids of the shortlisted facts for each document fact (may include the fact itself)
	 * @param facts               every shortlisted fact, by id
	 * @param commonTerms         terms to ignore for every pair (common in the workspace's pool)
	 * @param documentCommonTerms terms also ignored for within-document pairs (common in the document)
	 */
	static Result select(long documentId, List<FactSnapshot> documentFacts, Map<Long, List<Long>> shortlist,
			Map<Long, FactSnapshot> facts, Set<String> commonTerms, Set<String> documentCommonTerms,
			double minSimilarity, int maxPerFact) {
		Set<String> withinCommon = new HashSet<>(commonTerms);
		withinCommon.addAll(documentCommonTerms);
		Map<Long, Set<String>> crossTerms = new HashMap<>();
		Map<Long, Set<String>> withinTerms = new HashMap<>();
		Map<Long, Set<String>> attributeTerms = new HashMap<>();
		Map<String, Optional<SkipReason>> evaluated = new HashMap<>();
		Map<SkipReason, Integer> skipped = new EnumMap<>(SkipReason.class);
		Map<String, CandidatePair> selected = new LinkedHashMap<>();
		for (FactSnapshot fact : documentFacts) {
			if (crossTerms.computeIfAbsent(fact.id(), id -> informative(fact.terms(), commonTerms)).isEmpty()) {
				continue;
			}
			List<CandidatePair> survivors = new ArrayList<>();
			for (long otherId : shortlist.getOrDefault(fact.id(), List.of())) {
				FactSnapshot other = facts.get(otherId);
				if (otherId == fact.id() || other == null) {
					continue;
				}
				boolean within = other.documentId() == documentId;
				Map<Long, Set<String>> cache = within ? withinTerms : crossTerms;
				Set<String> ignored = within ? withinCommon : commonTerms;
				Set<String> factTerms = cache.computeIfAbsent(fact.id(), id -> informative(fact.terms(), ignored));
				Set<String> otherTerms = cache.computeIfAbsent(otherId, id -> informative(other.terms(), ignored));
				double similarity = FactTerms.similarity(factTerms, otherTerms);
				if (similarity < minSimilarity && (within
						|| !sharesAttributeTerm(fact, other, commonTerms, attributeTerms))) {
					continue;
				}
				String key = CandidatePair.key(fact.id(), otherId);
				Optional<SkipReason> reason = evaluated.get(key);
				if (reason == null) {
					reason = ConflictRules.skip(fact, other);
					evaluated.put(key, reason);
					reason.ifPresent(r -> skipped.merge(r, 1, Integer::sum));
				}
				if (reason.isEmpty()) {
					survivors.add(pair(documentId, fact, other, similarity));
				}
			}
			survivors.stream()
					.sorted(Comparator.comparingDouble(CandidatePair::similarity).reversed()
							.thenComparingLong(p -> otherId(p, fact.id())))
					.limit(maxPerFact)
					.forEach(p -> selected.putIfAbsent(CandidatePair.key(p.fact().id(), p.other().id()), p));
		}
		List<CandidatePair> pairs = selected.values().stream()
				.sorted(Comparator.comparingDouble(CandidatePair::similarity).reversed()
						.thenComparingLong(p -> p.fact().id())
						.thenComparingLong(p -> p.other().id()))
				.toList();
		return new Result(evaluated.size(), skipped, pairs);
	}

	/**
	 * Whether two prose facts' attributes share a term that is not common in the workspace. The attribute says what
	 * is stated, while the entity is often worded differently across documents ("paid holiday | full-time
	 * entitlement" and "annual leave | entitlement"). Not for spreadsheet cells, whose "attribute" is a row label
	 * (often a name such as a supplier's), so a shared word there says little.
	 */
	private static boolean sharesAttributeTerm(FactSnapshot fact, FactSnapshot other, Set<String> commonTerms,
			Map<Long, Set<String>> cache) {
		if (fact.source() == FactSource.SPREADSHEET || other.source() == FactSource.SPREADSHEET) {
			return false;
		}
		Set<String> factTerms = cache.computeIfAbsent(fact.id(),
				id -> informative(FactTerms.of(fact.attribute()), commonTerms));
		Set<String> otherTerms = cache.computeIfAbsent(other.id(),
				id -> informative(FactTerms.of(other.attribute()), commonTerms));
		return factTerms.stream().anyMatch(otherTerms::contains);
	}

	/** A within-document pair is stored with the lower id first, so it reads the same from either side. */
	private static CandidatePair pair(long documentId, FactSnapshot fact, FactSnapshot other, double similarity) {
		if (other.documentId() != documentId) {
			return new CandidatePair(fact, other, ConflictScope.CROSS_DOCUMENT, similarity);
		}
		return fact.id() < other.id()
				? new CandidatePair(fact, other, ConflictScope.WITHIN_DOCUMENT, similarity)
				: new CandidatePair(other, fact, ConflictScope.WITHIN_DOCUMENT, similarity);
	}

	private static long otherId(CandidatePair pair, long factId) {
		return pair.fact().id() == factId ? pair.other().id() : pair.fact().id();
	}
}
