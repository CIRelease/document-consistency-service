package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.repository.ConflictRepository;
import com.manish.consistency.repository.DocumentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the conflicts found for a document. Decisions on them come with the review step.
 */
@Service
public class ConflictService {

	/** Open before resolved, dismissed and closed. */
	private static final Map<ConflictStatus, Integer> STATUS_ORDER = Map.of(ConflictStatus.OPEN, 0,
			ConflictStatus.RESOLVED, 1, ConflictStatus.AUTO_DISMISSED, 2, ConflictStatus.CLOSED, 3);

	/** The most serious proposals first. */
	private static final Map<ConflictCategory, Integer> CATEGORY_ORDER = Map.of(ConflictCategory.CONTRADICTION, 0,
			ConflictCategory.AMBIGUOUS, 1, ConflictCategory.LEGITIMATE_UPDATE, 2, ConflictCategory.NOT_A_CONFLICT, 3);

	static final Comparator<ConflictResponse> ORDER = Comparator
			.comparing((ConflictResponse c) -> STATUS_ORDER.get(c.status()))
			.thenComparing(c -> CATEGORY_ORDER.get(c.proposedCategory()))
			.thenComparing(ConflictResponse::confidence, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
			.thenComparing(ConflictResponse::id);

	private final DocumentRepository documentRepository;
	private final ConflictRepository conflictRepository;

	public ConflictService(DocumentRepository documentRepository, ConflictRepository conflictRepository) {
		this.documentRepository = documentRepository;
		this.conflictRepository = conflictRepository;
	}

	/**
	 * The document's conflicts: open first, then by proposed category (contradictions first) and confidence; or a
	 * 404 if the document does not exist.
	 */
	@Transactional(readOnly = true)
	public List<ConflictResponse> listForDocument(long documentId) {
		if (!documentRepository.existsById(documentId)) {
			throw new ResourceNotFoundException("Document " + documentId + " was not found.");
		}
		return conflictRepository.findByDocumentIdWithFacts(documentId).stream()
				.map(ConflictResponse::from)
				.sorted(ORDER)
				.toList();
	}
}
