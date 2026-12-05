package com.manish.consistency.service;

import java.util.Map;

import com.manish.consistency.model.AuditEventType;
import com.manish.consistency.model.Document;
import com.manish.consistency.repository.DocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Marks a document FAILED with a short reason and records the matching audit event, in its own REQUIRES_NEW
 * transaction, for the background processing steps. Never throws: if the change cannot be written, it logs an error.
 */
@Component
class DocumentFailureRecorder {

	private static final Logger log = LoggerFactory.getLogger(DocumentFailureRecorder.class);

	private final DocumentRepository documentRepository;
	private final AuditService auditService;
	private final TransactionTemplate transaction;

	DocumentFailureRecorder(DocumentRepository documentRepository, AuditService auditService,
			PlatformTransactionManager transactionManager) {
		this.documentRepository = documentRepository;
		this.auditService = auditService;
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	void fail(long documentId, String reason, AuditEventType eventType) {
		try {
			transaction.executeWithoutResult(status -> {
				Document document = documentRepository.findById(documentId).orElseThrow();
				document.markFailed(reason);
				auditService.record(document.getWorkspace(), document, TextExtractionService.SYSTEM_ACTOR, eventType,
						Map.of("reason", reason));
			});
			log.debug("Document {} -> FAILED ({})", documentId, eventType);
		}
		catch (RuntimeException ex) {
			log.error("Could not mark document {} as FAILED; it may be left in PROCESSING", documentId, ex);
		}
	}
}
