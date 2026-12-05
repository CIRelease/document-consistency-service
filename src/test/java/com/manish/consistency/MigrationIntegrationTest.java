package com.manish.consistency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.manish.consistency.support.IntegrationTest;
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

	private void insertDocument(long workspaceId, String sha256, String status) {
		jdbc.update("""
				INSERT INTO document (workspace_id, original_filename, file_format, sha256, size_bytes,
				                      storage_path, status, uploaded_by, uploaded_at)
				VALUES (?, 'file.pdf', 'PDF', ?, 1, 'path', ?, 'tester', UTC_TIMESTAMP(6))""",
				workspaceId, sha256, status);
	}
}
