package com.manish.consistency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
class MigrationIntegrationTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void flywayCreatesAllTables() {
		List<String> tables = jdbc.queryForList(
				"SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()", String.class);

		assertThat(tables).contains("workspace", "document", "document_chunk", "fact", "fact_term", "conflict",
				"audit_event");
	}

	@Test
	void seedCreatesExactlyOneWorkspace() {
		Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM workspace", Integer.class);

		assertThat(count).isEqualTo(1);
	}

	@Test
	@Transactional
	void sameFileCannotBeLiveTwiceButCanBeUploadedAgainAfterRejection() {
		long workspaceId = jdbc.queryForObject("SELECT MIN(id) FROM workspace", Long.class);
		String sha = "a".repeat(64);

		insertDocument(workspaceId, sha, "ACCEPTED");
		assertThatThrownBy(() -> insertDocument(workspaceId, sha, "UPLOADED"))
				.isInstanceOf(DuplicateKeyException.class);

		jdbc.update("UPDATE document SET status = 'REJECTED' WHERE sha256 = ?", sha);
		insertDocument(workspaceId, sha, "UPLOADED");
		insertDocument(workspaceId, sha, "FAILED");

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document WHERE sha256 = ?", Integer.class, sha))
				.isEqualTo(3);
	}

	@Test
	@Transactional
	void checkConstraintRejectsUnknownStatus() {
		long workspaceId = jdbc.queryForObject("SELECT MIN(id) FROM workspace", Long.class);

		assertThatThrownBy(() -> insertDocument(workspaceId, "b".repeat(64), "ARCHIVED"))
				.isInstanceOf(DataAccessException.class)
				.hasMessageContaining("ck_document_status");
	}

	/** V6: a kept fact goes with KEEP_THIS and nothing else, including when the resolution is still NULL. */
	@Test
	@Transactional
	void keptFactIsAllowedOnlyWithKeepThis() {
		long workspaceId = jdbc.queryForObject("SELECT MIN(id) FROM workspace", Long.class);
		insertDocument(workspaceId, "c".repeat(64), "REVIEW_REQUIRED");
		long documentId = jdbc.queryForObject("SELECT MAX(id) FROM document", Long.class);
		jdbc.update("INSERT INTO document_chunk (document_id, seq, location_type, location_label, text) "
				+ "VALUES (?, 0, 'PARAGRAPH', '¶1', 'x')", documentId);
		long chunkId = jdbc.queryForObject("SELECT MAX(id) FROM document_chunk", Long.class);
		long a = insertFact(workspaceId, documentId, chunkId);
		long b = insertFact(workspaceId, documentId, chunkId);
		jdbc.update("""
				INSERT INTO conflict (workspace_id, document_id, fact_id, other_fact_id, scope, proposed_category,
				                      rationale, similarity, detection_method, status, created_at)
				VALUES (?, ?, ?, ?, 'WITHIN_DOCUMENT', 'CONTRADICTION', 'r', 1, 'LLM_JUDGE', 'OPEN',
				        UTC_TIMESTAMP(6))""", workspaceId, documentId, a, b);
		long conflictId = jdbc.queryForObject("SELECT MAX(id) FROM conflict", Long.class);

		assertThatThrownBy(() -> jdbc.update("UPDATE conflict SET resolution_fact_id = ? WHERE id = ?", a, conflictId))
				.as("kept fact while the resolution is NULL")
				.isInstanceOf(DataAccessException.class)
				.hasMessageContaining("ck_conflict_resolution_fact");
		assertThatThrownBy(() -> jdbc.update("UPDATE conflict SET resolution = 'BOTH_VALID', resolution_fact_id = ? "
				+ "WHERE id = ?", a, conflictId))
				.isInstanceOf(DataAccessException.class)
				.hasMessageContaining("ck_conflict_resolution_fact");
		assertThatThrownBy(() -> jdbc.update("UPDATE conflict SET resolution = 'KEEP_THIS' WHERE id = ?", conflictId))
				.as("KEEP_THIS without a kept fact")
				.isInstanceOf(DataAccessException.class)
				.hasMessageContaining("ck_conflict_resolution_fact");
		jdbc.update("UPDATE conflict SET resolution = 'KEEP_THIS', resolution_fact_id = ?, status = 'RESOLVED' "
				+ "WHERE id = ?", a, conflictId);
		jdbc.update("UPDATE conflict SET status = 'CLOSED' WHERE id = ?", conflictId);
	}

	private long insertFact(long workspaceId, long documentId, long chunkId) {
		jdbc.update("""
				INSERT INTO fact (workspace_id, document_id, chunk_id, category, entity, attribute, attribute_key,
				                  value_text, value_type, quote, source, status, created_at)
				VALUES (?, ?, ?, 'OTHER', 'e', 'a', 'a', 'v', 'TEXT', 'q', 'LLM', 'PENDING', UTC_TIMESTAMP(6))""",
				workspaceId, documentId, chunkId);
		return jdbc.queryForObject("SELECT MAX(id) FROM fact", Long.class);
	}

	private void insertDocument(long workspaceId, String sha256, String status) {
		jdbc.update("""
				INSERT INTO document (workspace_id, original_filename, file_format, sha256, size_bytes,
				                      storage_path, status, uploaded_by, uploaded_at)
				VALUES (?, 'file.pdf', 'PDF', ?, 1, 'path', ?, 'tester', UTC_TIMESTAMP(6))""",
				workspaceId, sha256, status);
	}
}
