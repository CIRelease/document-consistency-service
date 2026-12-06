package com.manish.consistency.service.document;

import com.manish.consistency.config.AsyncConfig;
import com.manish.consistency.service.conflict.ConflictDetectionService;
import com.manish.consistency.service.fact.FactExtractionService;
import com.manish.consistency.service.text.TextExtractionService;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Runs the background processing of an upload once it has committed, on the bounded extraction executor: text
 * extraction, then fact extraction, then conflict detection. Each step runs only if the one before it succeeded.
 */
@Component
public class DocumentExtractionListener {

	private final TextExtractionService textExtractionService;
	private final FactExtractionService factExtractionService;
	private final ConflictDetectionService conflictDetectionService;

	public DocumentExtractionListener(TextExtractionService textExtractionService,
			FactExtractionService factExtractionService, ConflictDetectionService conflictDetectionService) {
		this.textExtractionService = textExtractionService;
		this.factExtractionService = factExtractionService;
		this.conflictDetectionService = conflictDetectionService;
	}

	@Async(AsyncConfig.EXTRACTION_EXECUTOR)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onDocumentUploaded(DocumentUploadedEvent event) {
		if (textExtractionService.extract(event.documentId())
				&& factExtractionService.extract(event.documentId())) {
			conflictDetectionService.detect(event.documentId());
		}
	}
}
