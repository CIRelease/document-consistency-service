package com.manish.consistency.repository;

import java.util.List;

import com.manish.consistency.model.Fact;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FactRepository extends JpaRepository<Fact, Long> {

	/** A document's facts in document order (by chunk, then in the order they were stored), chunks loaded. */
	@Query("select f from Fact f join fetch f.chunk c where f.document.id = :documentId order by c.seq, f.id")
	List<Fact> findByDocumentIdWithChunk(@Param("documentId") Long documentId);

	boolean existsByDocumentId(Long documentId);
}
