package com.manish.consistency.repository;

import java.util.Collection;
import java.util.List;

import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactStatus;
import org.springframework.data.jpa.repository.JpaRepository;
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

	/** Changes the status of a document's facts that have one status to another; returns how many changed. */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Fact f set f.status = :to where f.document.id = :documentId and f.status = :from")
	int updateStatusByDocument(@Param("documentId") Long documentId, @Param("from") FactStatus from,
			@Param("to") FactStatus to);
}
