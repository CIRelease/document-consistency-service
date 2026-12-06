package com.manish.consistency.repository;

import java.util.Collection;
import java.util.List;

import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FactRepository extends JpaRepository<Fact, Long> {

	/** A document's facts in document order (by chunk, then in the order they were stored), chunks loaded. */
	@Query("select f from Fact f join fetch f.chunk c where f.document.id = :documentId order by c.seq, f.id")
	List<Fact> findByDocumentIdWithChunk(@Param("documentId") Long documentId);

	/** The given facts, with their chunks and documents loaded. */
	@Query("select f from Fact f join fetch f.chunk join fetch f.document where f.id in :ids")
	List<Fact> findByIdInWithChunkAndDocument(@Param("ids") Collection<Long> ids);

	boolean existsByDocumentId(Long documentId);

	long countByDocumentId(Long documentId);

	/** How many of a document's facts each other document superseded, by the superseding document. */
	@Query("""
			select n.document.id as documentId, n.document.originalFilename as filename, count(f) as facts
			from Fact f join f.supersededBy n
			where f.document.id = :documentId and f.status = :status
			group by n.document.id, n.document.originalFilename
			order by n.document.id""")
	List<SupersedingDocument> countSupersededBy(@Param("documentId") Long documentId,
			@Param("status") FactStatus status);

	/** A document that superseded some facts of another, and how many. */
	interface SupersedingDocument {

		Long getDocumentId();

		String getFilename();

		Long getFacts();
	}

	/** A document's facts with the given status. */
	List<Fact> findByDocumentIdAndStatus(Long documentId, FactStatus status);

	/**
	 * The given facts, locked (SELECT … FOR UPDATE) for the accept-time currency check. No fetch join: that would
	 * lock the joined document rows too.
	 */
	// Ascending id order: concurrent accepts always take row locks in the same order, so they cannot deadlock.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select f from Fact f where f.id in :ids order by f.id")
	List<Fact> findByIdInForUpdate(@Param("ids") Collection<Long> ids);

	/** Changes the status of a document's facts that have one status to another; returns how many changed. */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Fact f set f.status = :to where f.document.id = :documentId and f.status = :from")
	int updateStatusByDocument(@Param("documentId") Long documentId, @Param("from") FactStatus from,
			@Param("to") FactStatus to);
}
