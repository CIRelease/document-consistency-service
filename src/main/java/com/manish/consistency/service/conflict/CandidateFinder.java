package com.manish.consistency.service.conflict;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.repository.FactTermRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Finds the candidate pairs of a document from the database, without loading every fact in the workspace. The pool
 * is the workspace's CURRENT facts from other documents plus the document's own facts.
 * <ol>
 * <li>Counts the pool and how many pool facts have each term, to find the terms too common to be evidence.</li>
 * <li>For each distinct set of informative terms among the document's facts (a spreadsheet row across twelve months
 * has one), shortlists the pool facts that share the most of them, with one bounded query.</li>
 * <li>Loads the shortlisted facts and their terms, and hands everything to {@link CandidateSelection}.</li>
 * </ol>
 * Runs in the caller's (read-only) transaction.
 */
@Component
class CandidateFinder {

	private static final Logger log = LoggerFactory.getLogger(CandidateFinder.class);

	/** Facts loaded from the database per query. */
	private static final int LOAD_CHUNK = 500;

	private final FactRepository factRepository;
	private final FactTermRepository factTermRepository;
	private final AppProperties.Detection settings;

	CandidateFinder(FactRepository factRepository, FactTermRepository factTermRepository, AppProperties properties) {
		this.factRepository = factRepository;
		this.factTermRepository = factTermRepository;
		this.settings = properties.detection();
	}

	/**
	 * @param documentFacts the document's facts, in document order
	 * @param poolSize      facts in the comparison pool
	 * @param commonTerms         number of terms ignored as too common in the workspace
	 * @param documentCommonTerms number of terms also ignored for within-document pairs
	 * @param selection           the candidate pairs and the rule counts
	 */
	record Result(List<FactSnapshot> documentFacts, long poolSize, int commonTerms, int documentCommonTerms,
			CandidateSelection.Result selection) {

		Result {
			documentFacts = List.copyOf(documentFacts);
		}
	}

	Result find(long workspaceId, long documentId) {
		List<Fact> facts = factRepository.findByDocumentIdWithChunk(documentId);
		Map<Long, Set<String>> termsById = factTermRepository.termsOf(facts.stream().map(Fact::getId).toList());
		List<FactSnapshot> documentFacts = facts.stream()
				.map(fact -> FactSnapshot.from(fact, termsById.getOrDefault(fact.getId(), Set.of())))
				.toList();
		long poolSize = factTermRepository.poolSize(workspaceId, documentId);

		Set<String> documentTerms = new TreeSet<>();
		documentFacts.forEach(fact -> documentTerms.addAll(fact.terms()));
		Map<String, Integer> frequency = new HashMap<>(
				factTermRepository.documentFrequencies(workspaceId, documentId, documentTerms));
		Set<String> common = CandidateSelection.commonTerms(frequency, poolSize, settings.commonTermShare(),
				settings.commonTermMinFacts());

		Map<Long, List<Long>> shortlist = shortlist(workspaceId, documentId, documentFacts, common);
		Set<Long> shortlistedIds = new HashSet<>();
		shortlist.values().forEach(shortlistedIds::addAll);
		Map<Long, FactSnapshot> shortlisted = load(shortlistedIds, documentFacts);

		// Terms the shortlisted facts have but the document does not: find out which of them are common too, so
		// both sides of a pair are scored the same way.
		Set<String> otherTerms = new TreeSet<>();
		shortlisted.values().forEach(fact -> otherTerms.addAll(fact.terms()));
		otherTerms.removeAll(frequency.keySet());
		otherTerms.removeAll(documentTerms);
		if (!otherTerms.isEmpty()) {
			frequency.putAll(factTermRepository.documentFrequencies(workspaceId, documentId, otherTerms));
			common = CandidateSelection.commonTerms(frequency, poolSize, settings.commonTermShare(),
					settings.commonTermMinFacts());
		}

		Set<String> documentCommon = CandidateSelection.documentCommonTerms(documentFacts,
				settings.documentCommonTermShare(), settings.documentCommonTermMinFacts());
		CandidateSelection.Result selection = CandidateSelection.select(documentId, documentFacts, shortlist,
				shortlisted, common, documentCommon, settings.minSimilarity(), settings.maxCandidatesPerFact());
		log.debug("Document {} candidates: {} facts, pool {}, {} common terms, {} document-common terms, {} term "
				+ "sets, {} facts shortlisted, {} candidate pairs, {} skipped by rule, {} to judge", documentId,
				documentFacts.size(), poolSize, common.size(), documentCommon.size(),
				shortlist.values().stream().distinct().count(), shortlisted.size(), selection.candidates(),
				selection.skippedTotal(), selection.pairs().size());
		return new Result(documentFacts, poolSize, common.size(), documentCommon.size(), selection);
	}

	/** One query per distinct set of informative terms; every fact with that set gets the same shortlist. */
	private Map<Long, List<Long>> shortlist(long workspaceId, long documentId, List<FactSnapshot> documentFacts,
			Set<String> common) {
		Map<Set<String>, List<Long>> byTerms = new LinkedHashMap<>();
		Map<Long, List<Long>> result = new HashMap<>();
		for (FactSnapshot fact : documentFacts) {
			Set<String> terms = new TreeSet<>(CandidateSelection.informative(fact.terms(), common));
			if (terms.isEmpty()) {
				continue;
			}
			List<Long> ids = byTerms.computeIfAbsent(terms, t -> factTermRepository
					.shortlist(workspaceId, documentId, limited(t), settings.shortlistPerFact()).stream()
					.map(FactTermRepository.Match::factId).toList());
			result.put(fact.id(), ids);
		}
		return result;
	}

	/** A fact's terms never come near the IN-list limit, but the query must stay bounded. */
	private static List<String> limited(Set<String> terms) {
		return terms.stream().limit(FactTermRepository.IN_LIST_LIMIT).toList();
	}

	/** The shortlisted facts as snapshots; the document's own facts are already loaded. */
	private Map<Long, FactSnapshot> load(Set<Long> ids, List<FactSnapshot> documentFacts) {
		Map<Long, FactSnapshot> result = new HashMap<>();
		documentFacts.stream().filter(fact -> ids.contains(fact.id())).forEach(fact -> result.put(fact.id(), fact));
		List<Long> missing = ids.stream().filter(id -> !result.containsKey(id)).sorted().toList();
		for (int i = 0; i < missing.size(); i += LOAD_CHUNK) {
			List<Long> chunk = missing.subList(i, Math.min(missing.size(), i + LOAD_CHUNK));
			List<Fact> facts = factRepository.findByIdInWithChunkAndDocument(chunk);
			Map<Long, Set<String>> terms = factTermRepository.termsOf(chunk);
			for (Fact fact : facts) {
				result.put(fact.getId(), FactSnapshot.from(fact, terms.getOrDefault(fact.getId(), Set.of())));
			}
		}
		return result;
	}
}
