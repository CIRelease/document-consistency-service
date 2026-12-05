package com.manish.consistency.service;

import com.manish.consistency.config.AsyncConfig;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Starts text extraction once an upload has committed, on the bounded extraction executor.
 */
@Component
public class DocumentExtractionListener {

	private final TextExtractionService textExtractionService;

	public DocumentExtractionListener(TextExtractionService textExtractionService) {
		this.textExtractionService = textExtractionService;
	}

	@Async(AsyncConfig.EXTRACTION_EXECUTOR)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onDocumentUploaded(DocumentUploadedEvent event) {
		textExtractionService.extract(event.documentId());
	}
}
