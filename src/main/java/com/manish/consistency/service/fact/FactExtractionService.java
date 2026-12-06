package com.manish.consistency.service.fact;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.manish.consistency.client.LlmClient;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.exception.FactExtractionException;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmUnavailableException;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.repository.DocumentChunkRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.repository.FactTermRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.conflict.FactTerms;
import com.manish.consistency.service.document.DocumentFailureRecorder;
import com.manish.consistency.service.storage.DocumentStorage;
import com.manish.consistency.service.text.Spreadsheet;
import com.manish.consistency.service.text.SpreadsheetReader;
import com.manish.consistency.service.text.TextExtractionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a document's stored chunks into checked, normalised facts in status PENDING, with their content words
 * ({@link FactTerms}) for candidate lookup. The document stays PROCESSING, because conflict detection comes next.
 * <ul>
 * <li>Prose facts are found by the LLM and checked in code ({@link LlmFactExtractor}).</li>
 * <li>Spreadsheet facts are read from the cells in code ({@link SpreadsheetFactExtractor}).</li>
 * </ul>
 * A document's facts are stored all together or not at all. Database steps run in short REQUIRES_NEW transactions,
 * and LLM calls run outside any transaction, as in {@link TextExtractionService}.
 */
@Service
public class FactExtractionService {

	private static final Logger log = LoggerFactory.getLogger(FactExtractionService.class);

	static final String UNEXPECTED = "Fact extraction failed unexpectedly.";
	static final String LLM_UNAVAILABLE = "Fact extraction needs the LLM, which is unavailable. ";
	static final String LLM_FAILED = "Fact extraction failed: ";

	private final DocumentRepository documentRepository;
	private final DocumentChunkRepository chunkRepository;
	private final FactRepository factRepository;
	private final FactTermRepository factTermRepository;
	private final DocumentStorage documentStorage;
	private final SpreadsheetReader spreadsheetReader;
	private final AuditService auditService;
	private final DocumentFailureRecorder failureRecorder;
	private final LlmFactExtractor llmFactExtractor;
	private final SpreadsheetFactExtractor spreadsheetFactExtractor = new SpreadsheetFactExtractor();
	private final TransactionTemplate transaction;
	private final Clock clock;

	FactExtractionService(DocumentRepository documentRepository, DocumentChunkRepository chunkRepository,
			FactRepository factRepository, FactTermRepository factTermRepository, DocumentStorage documentStorage,
			SpreadsheetReader spreadsheetReader, LlmClient llmClient, FactExtractionPrompt prompt,
			AuditService auditService, DocumentFailureRecorder failureRecorder, AppProperties properties,
			JsonMapper jsonMapper, PlatformTransactionManager transactionManager, Clock clock) {
		this.documentRepository = documentRepository;
		this.chunkRepository = chunkRepository;
		this.factRepository = factRepository;
		this.factTermRepository = factTermRepository;
		this.documentStorage = documentStorage;
		this.spreadsheetReader = spreadsheetReader;
		this.auditService = auditService;
		this.failureRecorder = failureRecorder;
		this.llmFactExtractor = new LlmFactExtractor(llmClient, prompt, new FactReplyParser(jsonMapper),
				properties.llm());
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.clock = clock;
	}

	/**
	 * Extracts and stores the facts of a PROCESSING document; on failure → FAILED with a short reason. A document that
	 * is not PROCESSING, or already has facts, is skipped, so a repeated call is harmless.
	 *
	 * @return whether facts were stored (possibly none), so the next processing step may run
	 */
	public boolean extract(long documentId) {
		long started = System.nanoTime();
		try {
			Optional<Target> loaded = transaction.execute(status -> load(documentId));
			if (loaded == null || loaded.isEmpty()) {
				return false;
			}
			Target target = loaded.get();
			List<ExtractedFact> spreadsheetFacts = target.format() == FileFormat.XLSX
					? spreadsheetFacts(documentId, target)
					: List.of();
			LlmFactExtractor.Result llmResult = llmFactExtractor.extract(documentId, target.chunks());
			transaction.executeWithoutResult(status -> store(documentId, spreadsheetFacts, llmResult));
			log.info("Document {} facts extracted: {} facts ({} LLM, {} spreadsheet, {} dropped) from {} batches "
					+ "({} split after a truncated reply) in {} ms", documentId,
					spreadsheetFacts.size() + llmResult.facts().size(), llmResult.facts().size(),
					spreadsheetFacts.size(), llmResult.dropped(), llmResult.batches(), llmResult.splits(),
					(System.nanoTime() - started) / 1_000_000);
			return true;
		}
		catch (FactExtractionException | DocumentExtractionException ex) {
			log.warn("Document {} failed fact extraction: {}", documentId, ex.getMessage());
			failureRecorder.fail(documentId, ex.getMessage(), AuditEventType.FACT_EXTRACTION_FAILED);
		}
		catch (LlmUnavailableException ex) {
			log.warn("Document {} failed fact extraction: LLM unavailable", documentId);
			failureRecorder.fail(documentId, LLM_UNAVAILABLE + ex.getMessage(), AuditEventType.FACT_EXTRACTION_FAILED);
		}
		catch (LlmCallException ex) {
			// The client has already logged the failure with its details.
			log.warn("Document {} failed fact extraction: {}", documentId, ex.getMessage());
			failureRecorder.fail(documentId, LLM_FAILED + ex.getMessage(), AuditEventType.FACT_EXTRACTION_FAILED);
		}
		catch (Exception ex) {
			log.error("Document {} fact extraction failed unexpectedly", documentId, ex);
			failureRecorder.fail(documentId, UNEXPECTED, AuditEventType.FACT_EXTRACTION_FAILED);
		}
		return false;
	}

	private Optional<Target> load(long documentId) {
		Document document = documentRepository.findById(documentId).orElse(null);
		if (document == null) {
			log.warn("Document {} not found; skipping fact extraction", documentId);
			return Optional.empty();
		}
		if (document.getStatus() != DocumentStatus.PROCESSING) {
			log.warn("Document {} is {}; skipping fact extraction", documentId, document.getStatus());
			return Optional.empty();
		}
		if (factRepository.existsByDocumentId(documentId)) {
			log.warn("Document {} already has facts; skipping fact extraction", documentId);
			return Optional.empty();
		}
		List<LlmChunk> chunks = chunkRepository.findByDocumentIdOrderBySeqAsc(documentId).stream()
				.map(LlmChunk::from).toList();
		return Optional.of(new Target(document.getFileFormat(), document.getStoragePath(), chunks));
	}

	private List<ExtractedFact> spreadsheetFacts(long documentId, Target target) throws IOException {
		Spreadsheet spreadsheet;
		try (InputStream content = documentStorage.open(target.storageKey())) {
			spreadsheet = spreadsheetReader.read(content);
		}
		SpreadsheetFactExtractor.Result result = spreadsheetFactExtractor.extract(spreadsheet, target.chunks());
		log.debug("Document {} spreadsheet: {} facts, {} number or date cells skipped", documentId,
				result.facts().size(), result.skipped());
		return result.facts();
	}

	private void store(long documentId, List<ExtractedFact> spreadsheetFacts, LlmFactExtractor.Result llmResult) {
		Document document = documentRepository.findById(documentId).orElseThrow();
		if (document.getStatus() != DocumentStatus.PROCESSING) {
			throw new FactExtractionException("The document changed status during fact extraction.");
		}
		Instant now = Instant.now(clock);
		List<Fact> facts = new ArrayList<>();
		for (ExtractedFact fact : spreadsheetFacts) {
			facts.add(toEntity(document, fact, null, null, now));
		}
		for (LlmFactExtractor.LlmFact found : llmResult.facts()) {
			facts.add(toEntity(document, found.fact(), FactExtractionPrompt.VERSION, found.model(), now));
		}
		factRepository.saveAll(facts);
		// The terms are written with plain JDBC on the same connection, so the fact rows must be flushed first.
		factRepository.flush();
		Map<Long, Set<String>> terms = new LinkedHashMap<>();
		facts.forEach(fact -> terms.put(fact.getId(), FactTerms.of(fact.getEntity(), fact.getAttribute())));
		factTermRepository.insert(document.getWorkspace().getId(), terms);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("factCount", facts.size());
		payload.put("llmFacts", llmResult.facts().size());
		payload.put("spreadsheetFacts", spreadsheetFacts.size());
		payload.put("droppedFacts", llmResult.dropped());
		payload.put("batches", llmResult.batches());
		payload.put("batchSplits", llmResult.splits());
		payload.put("inputTokens", llmResult.inputTokens());
		payload.put("outputTokens", llmResult.outputTokens());
		payload.put("cacheHits", llmResult.cacheHits());
		auditService.record(document.getWorkspace(), document, TextExtractionService.SYSTEM_ACTOR,
				AuditEventType.FACTS_EXTRACTED, payload);
	}

	private Fact toEntity(Document document, ExtractedFact fact, String promptVersion, String model, Instant now) {
		return new Fact(document, chunkRepository.getReferenceById(fact.chunkId()), fact.category(), fact.entity(),
				fact.attribute(), fact.attributeKey(), fact.qualifier(), fact.value(), fact.quote(), fact.source(),
				promptVersion, model, now);
	}

	private record Target(FileFormat format, String storageKey, List<LlmChunk> chunks) {
	}
}
