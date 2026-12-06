package com.manish.consistency.service.text;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentChunk;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.repository.DocumentChunkRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.document.DocumentFailureRecorder;
import com.manish.consistency.service.storage.DocumentStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Extracts an uploaded document's text into located chunks.
 * <p>
 * Each database step runs in its own short REQUIRES_NEW transaction; the extraction itself runs outside any
 * transaction. REQUIRES_NEW matters when this runs on the uploading thread (synchronous executor): an after-commit
 * callback would otherwise join the already committed upload transaction and its changes would never be written.
 */
@Service
public class TextExtractionService {

	private static final Logger log = LoggerFactory.getLogger(TextExtractionService.class);

	/** Audit actor for background processing. */
	public static final String SYSTEM_ACTOR = "system";

	static final String NO_TEXT = "No extractable text was found (the document may be scanned images).";
	static final String UNEXPECTED = "Text extraction failed unexpectedly.";

	private final DocumentRepository documentRepository;
	private final DocumentChunkRepository chunkRepository;
	private final DocumentStorage documentStorage;
	private final AuditService auditService;
	private final DocumentFailureRecorder failureRecorder;
	private final Map<FileFormat, DocumentTextExtractor> extractors = new EnumMap<>(FileFormat.class);
	private final TransactionTemplate transaction;

	TextExtractionService(DocumentRepository documentRepository, DocumentChunkRepository chunkRepository,
			DocumentStorage documentStorage, AuditService auditService, DocumentFailureRecorder failureRecorder,
			List<DocumentTextExtractor> extractors, PlatformTransactionManager transactionManager) {
		this.documentRepository = documentRepository;
		this.chunkRepository = chunkRepository;
		this.documentStorage = documentStorage;
		this.auditService = auditService;
		this.failureRecorder = failureRecorder;
		for (DocumentTextExtractor extractor : extractors) {
			this.extractors.put(extractor.format(), extractor);
		}
		for (FileFormat format : FileFormat.values()) {
			if (!this.extractors.containsKey(format)) {
				throw new IllegalStateException("No text extractor for " + format);
			}
		}
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/**
	 * UPLOADED → PROCESSING, extract and store the chunks; on failure → FAILED with a short reason. Documents not in
	 * status UPLOADED are skipped, so a repeated event is harmless.
	 *
	 * @return whether chunks were stored, so the next processing step may run
	 */
	public boolean extract(long documentId) {
		long started = System.nanoTime();
		try {
			Optional<Target> target = transaction.execute(status -> start(documentId));
			if (target == null || target.isEmpty()) {
				return false;
			}
			List<ExtractedChunk> chunks;
			try (InputStream content = documentStorage.open(target.get().storageKey())) {
				chunks = extractors.get(target.get().format()).extract(content);
			}
			if (chunks.isEmpty()) {
				throw new DocumentExtractionException(NO_TEXT);
			}
			int characters = chunks.stream().mapToInt(chunk -> chunk.text().length()).sum();
			transaction.executeWithoutResult(status -> store(documentId, chunks, characters));
			log.info("Document {} extracted: {} chunks ({} chars) in {} ms", documentId, chunks.size(), characters,
					(System.nanoTime() - started) / 1_000_000);
			return true;
		}
		catch (DocumentExtractionException ex) {
			log.warn("Document {} failed text extraction: {}", documentId, ex.getMessage());
			failureRecorder.fail(documentId, ex.getMessage(), AuditEventType.DOCUMENT_FAILED);
		}
		catch (Exception ex) {
			log.error("Document {} text extraction failed unexpectedly", documentId, ex);
			failureRecorder.fail(documentId, UNEXPECTED, AuditEventType.DOCUMENT_FAILED);
		}
		return false;
	}

	private Optional<Target> start(long documentId) {
		Document document = documentRepository.findById(documentId).orElse(null);
		if (document == null) {
			log.warn("Document {} not found; skipping text extraction", documentId);
			return Optional.empty();
		}
		if (document.getStatus() != DocumentStatus.UPLOADED) {
			log.warn("Document {} is {}; skipping text extraction", documentId, document.getStatus());
			return Optional.empty();
		}
		document.startProcessing();
		log.debug("Document {} UPLOADED -> PROCESSING", documentId);
		return Optional.of(new Target(document.getStoragePath(), document.getFileFormat()));
	}

	private void store(long documentId, List<ExtractedChunk> extracted, int characters) {
		Document document = documentRepository.findById(documentId).orElseThrow();
		List<DocumentChunk> chunks = new ArrayList<>(extracted.size());
		for (int seq = 0; seq < extracted.size(); seq++) {
			ExtractedChunk chunk = extracted.get(seq);
			chunks.add(new DocumentChunk(document, seq, chunk.locationType(), chunk.locationLabel(), chunk.heading(),
					chunk.text()));
		}
		chunkRepository.saveAll(chunks);
		auditService.record(document.getWorkspace(), document, SYSTEM_ACTOR, AuditEventType.DOCUMENT_EXTRACTED,
				Map.of("chunkCount", chunks.size(), "characters", characters));
	}

	private record Target(String storageKey, FileFormat format) {
	}
}
