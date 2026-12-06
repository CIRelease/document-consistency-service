package com.manish.consistency.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentRepository extends JpaRepository<Document, Long> {

	List<Document> findByWorkspaceId(Long workspaceId, Sort sort);

	List<Document> findByWorkspaceIdAndStatus(Long workspaceId, DocumentStatus status, Sort sort);

	/** A document with this content in the workspace whose status is not one of the excluded (dead) statuses. */
	Optional<Document> findFirstByWorkspaceIdAndSha256AndStatusNotIn(Long workspaceId, String sha256,
			Collection<DocumentStatus> excludedStatuses);
}
