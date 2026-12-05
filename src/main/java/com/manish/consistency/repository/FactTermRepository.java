package com.manish.consistency.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The {@code fact_term} table: each fact's content words, for candidate lookup in conflict detection. Plain JDBC
 * rather than JPA: terms are written as one batch insert (thousands of rows for a large spreadsheet), and with an
 * assigned composite key JPA would read each row before inserting it.
 * <p>
 * The comparison pool of a document is the workspace's CURRENT facts from other documents plus the document's own
 * facts. Runs in the caller's transaction.
 */
@Repository
public class FactTermRepository {

	/** Largest IN list sent in one query. */
	public static final int IN_LIST_LIMIT = 1000;

	private static final String POOL = "((f.status = 'CURRENT' AND f.document_id <> :documentId) "
			+ "OR f.document_id = :documentId)";

	private final NamedParameterJdbcTemplate jdbc;

	public FactTermRepository(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** A shortlisted fact and how many of the searched terms it has. */
	public record Match(long factId, int shared) {
	}

	/** Stores the terms of each fact (all facts in the workspace). */
	public void insert(long workspaceId, Map<Long, ? extends Collection<String>> termsByFact) {
		List<MapSqlParameterSource> rows = new ArrayList<>();
		termsByFact.forEach((factId, terms) -> terms.forEach(term -> rows.add(new MapSqlParameterSource()
				.addValue("factId", factId).addValue("workspaceId", workspaceId).addValue("term", term))));
		if (rows.isEmpty()) {
			return;
		}
		jdbc.batchUpdate("INSERT INTO fact_term (fact_id, workspace_id, term) VALUES (:factId, :workspaceId, :term)",
				rows.toArray(MapSqlParameterSource[]::new));
	}

	/** Number of facts in the document's comparison pool. */
	public long poolSize(long workspaceId, long documentId) {
		Long count = jdbc.queryForObject("SELECT COUNT(*) FROM fact f WHERE f.workspace_id = :workspaceId AND " + POOL,
				new MapSqlParameterSource("workspaceId", workspaceId).addValue("documentId", documentId), Long.class);
		return count == null ? 0 : count;
	}

	/** For each of the given terms, the number of facts in the pool that have it (terms in no fact are left out). */
	public Map<String, Integer> documentFrequencies(long workspaceId, long documentId, Collection<String> terms) {
		Map<String, Integer> result = new HashMap<>();
		for (List<String> chunk : chunks(terms)) {
			MapSqlParameterSource params = new MapSqlParameterSource("workspaceId", workspaceId)
					.addValue("documentId", documentId).addValue("terms", chunk);
			jdbc.query("SELECT ft.term, COUNT(*) AS n FROM fact_term ft JOIN fact f ON f.id = ft.fact_id "
					+ "WHERE ft.workspace_id = :workspaceId AND ft.term IN (:terms) AND " + POOL + " GROUP BY ft.term",
					params, rs -> {
						result.put(rs.getString("term"), rs.getInt("n"));
					});
		}
		return result;
	}

	/**
	 * The pool facts sharing the most of the given terms, most shared first (ties by id), at most {@code limit}.
	 *
	 * @param terms at most {@value #IN_LIST_LIMIT} terms
	 */
	public List<Match> shortlist(long workspaceId, long documentId, Collection<String> terms, int limit) {
		if (terms.isEmpty()) {
			return List.of();
		}
		MapSqlParameterSource params = new MapSqlParameterSource("workspaceId", workspaceId)
				.addValue("documentId", documentId).addValue("terms", List.copyOf(terms)).addValue("limit", limit);
		return jdbc.query("SELECT ft.fact_id, COUNT(*) AS shared FROM fact_term ft JOIN fact f ON f.id = ft.fact_id "
				+ "WHERE ft.workspace_id = :workspaceId AND ft.term IN (:terms) AND " + POOL
				+ " GROUP BY ft.fact_id ORDER BY shared DESC, ft.fact_id LIMIT :limit",
				params, (rs, row) -> new Match(rs.getLong("fact_id"), rs.getInt("shared")));
	}

	/** The terms of each of the given facts. */
	public Map<Long, Set<String>> termsOf(Collection<Long> factIds) {
		Map<Long, Set<String>> result = new HashMap<>();
		for (List<Long> chunk : chunks(factIds)) {
			jdbc.query("SELECT fact_id, term FROM fact_term WHERE fact_id IN (:ids)",
					new MapSqlParameterSource("ids", chunk), rs -> {
						result.computeIfAbsent(rs.getLong("fact_id"), id -> new TreeSet<>()).add(rs.getString("term"));
					});
		}
		return result;
	}

	private static <T> List<List<T>> chunks(Collection<T> values) {
		List<T> all = List.copyOf(values);
		List<List<T>> chunks = new ArrayList<>();
		for (int i = 0; i < all.size(); i += IN_LIST_LIMIT) {
			chunks.add(all.subList(i, Math.min(all.size(), i + IN_LIST_LIMIT)));
		}
		return chunks;
	}
}
