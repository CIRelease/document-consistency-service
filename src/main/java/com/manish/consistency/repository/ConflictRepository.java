package com.manish.consistency.repository;

import java.util.List;

import com.manish.consistency.model.conflict.Conflict;
import org.springframework.data.jpa.repository.JpaRepository;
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
}
