package com.manish.consistency.repository;

import java.util.List;

import com.manish.consistency.model.document.DocumentChunk;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentChunkRepository extends JpaRepository<DocumentChunk, Long> {

	List<DocumentChunk> findByDocumentIdOrderBySeqAsc(Long documentId);

	long countByDocumentId(Long documentId);
}
