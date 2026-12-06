package com.manish.consistency.repository;

import java.util.List;
import java.util.Optional;

import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ConflictRepository extends JpaRepository<Conflict, Long> {

	/** A document's conflicts with both facts, their chunks and their documents loaded (unordered). */
	@Query("""
			select c from Conflict c
			join fetch c.fact f join fetch f.chunk join fetch f.document
			join fetch c.otherFact o join fetch o.chunk join fetch o.document
			where c.document.id = :documentId""")
	List<Conflict> findByDocumentIdWithFacts(@Param("documentId") Long documentId);

	/**
	 * A document's conflicts, locked (SELECT … FOR UPDATE) for an accept or reject, so a resolution saved meanwhile
	 * waits for the decision instead of being missed.
	 */
	// Ascending id order: concurrent accepts always take row locks in the same order, so they cannot deadlock.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Conflict c where c.document.id = :documentId order by c.id")
	List<Conflict> findByDocumentIdForUpdate(@Param("documentId") Long documentId);

	/** One conflict, locked (SELECT … FOR UPDATE) while it is resolved, so it cannot change under an accept. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Conflict c where c.id = :id")
	Optional<Conflict> findByIdForUpdate(@Param("id") Long id);

	long countByDocumentIdAndStatus(Long documentId, ConflictStatus status);

	/** A document's conflicts, without their facts (read-only summaries). */
	List<Conflict> findByDocumentId(Long documentId);

	/** Open conflicts per document of a workspace (documents without any are left out). */
	@Query("""
			select c.document.id as documentId, count(c) as open from Conflict c
			where c.workspace.id = :workspaceId and c.status = :status
			group by c.document.id""")
	List<DocumentCount> countByWorkspaceAndStatus(@Param("workspaceId") Long workspaceId,
			@Param("status") ConflictStatus status);

	/** A count per document. */
	interface DocumentCount {

		Long getDocumentId();

		Long getOpen();
	}
}
