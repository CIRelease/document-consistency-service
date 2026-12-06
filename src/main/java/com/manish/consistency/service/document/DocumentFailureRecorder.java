package com.manish.consistency.service.document;

import java.util.Map;

import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.text.TextExtractionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Marks a document FAILED with a short reason, discards any pending facts it has, and records the matching audit
 * event, in its own REQUIRES_NEW transaction, for the background processing steps. Never throws: if the change
 * cannot be written, it logs an error.
 */
@Component
public class DocumentFailureRecorder {

	private static final Logger log = LoggerFactory.getLogger(DocumentFailureRecorder.class);

	private final DocumentRepository documentRepository;
	private final FactRepository factRepository;
	private final AuditService auditService;
	private final TransactionTemplate transaction;

	DocumentFailureRecorder(DocumentRepository documentRepository, FactRepository factRepository,
			AuditService auditService, PlatformTransactionManager transactionManager) {
		this.documentRepository = documentRepository;
		this.factRepository = factRepository;
		this.auditService = auditService;
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	public void fail(long documentId, String reason, AuditEventType eventType) {
		try {
			transaction.executeWithoutResult(status -> {
				// Facts of a failed document are kept for audit but never compared (none exist before fact
				// extraction has stored them). Done first: the bulk update clears the persistence context.
				int discarded = factRepository.updateStatusByDocument(documentId, FactStatus.PENDING,
						FactStatus.DISCARDED);
				if (discarded > 0) {
					log.debug("Document {}: {} pending facts discarded", documentId, discarded);
				}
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
