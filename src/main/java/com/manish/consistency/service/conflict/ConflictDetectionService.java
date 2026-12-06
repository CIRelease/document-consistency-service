package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.manish.consistency.client.LlmClient;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.repository.ConflictRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.conflict.ConflictRules.SkipReason;
import com.manish.consistency.service.document.DocumentFailureRecorder;
import com.manish.consistency.service.fact.FactExtractionService;
import com.manish.consistency.service.text.TextExtractionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds the conflicts of a document whose facts have been extracted, stores every candidate pair for the analyst,
 * and moves the document from PROCESSING to REVIEW_REQUIRED (even with no conflicts, because the analyst still
 * accepts it). Code finds and filters the candidates ({@link CandidateFinder}), the LLM judges the pairs code
 * cannot settle ({@link LlmJudge}), and the analyst makes every final decision.
 * <p>
 * Judge failures never fail the document: those pairs are stored as AMBIGUOUS. Only an unexpected error (for
 * example a database failure) does. Database steps run in short REQUIRES_NEW transactions, and LLM calls run
 * outside any transaction, as in {@link FactExtractionService}.
 */
@Service
public class ConflictDetectionService {

	private static final Logger log = LoggerFactory.getLogger(ConflictDetectionService.class);

	static final String UNEXPECTED = "Conflict detection failed unexpectedly.";

	private final DocumentRepository documentRepository;
	private final FactRepository factRepository;
	private final ConflictRepository conflictRepository;
	private final CandidateFinder candidateFinder;
	private final LlmJudge llmJudge;
	private final AuditService auditService;
	private final DocumentFailureRecorder failureRecorder;
	private final BigDecimal autoDismissMinConfidence;
	private final TransactionTemplate transaction;
	private final TransactionTemplate readOnlyTransaction;
	private final Clock clock;

	ConflictDetectionService(DocumentRepository documentRepository, FactRepository factRepository,
			ConflictRepository conflictRepository, CandidateFinder candidateFinder, LlmClient llmClient,
			ConflictJudgePrompt prompt, AuditService auditService, DocumentFailureRecorder failureRecorder,
			AppProperties properties, JsonMapper jsonMapper, PlatformTransactionManager transactionManager,
			Clock clock) {
		this.documentRepository = documentRepository;
		this.factRepository = factRepository;
		this.conflictRepository = conflictRepository;
		this.candidateFinder = candidateFinder;
		this.llmJudge = new LlmJudge(llmClient, prompt, new JudgeReplyParser(jsonMapper), properties.llm(),
				properties.detection());
		this.auditService = auditService;
		this.failureRecorder = failureRecorder;
		this.autoDismissMinConfidence = BigDecimal.valueOf(properties.detection().autoDismissMinConfidence());
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.readOnlyTransaction = new TransactionTemplate(transactionManager);
		this.readOnlyTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.readOnlyTransaction.setReadOnly(true);
		this.clock = clock;
	}

	/**
	 * Detects and stores the conflicts of a PROCESSING document, then → REVIEW_REQUIRED; on an unexpected error →
	 * FAILED. A document that is not PROCESSING is skipped, so a repeated call is harmless.
	 *
	 * @return whether the document reached REVIEW_REQUIRED
	 */
	public boolean detect(long documentId) {
		long started = System.nanoTime();
		try {
			Optional<Long> workspaceId = readOnlyTransaction.execute(status -> load(documentId));
			if (workspaceId == null || workspaceId.isEmpty()) {
				return false;
			}
			CandidateFinder.Result found = readOnlyTransaction.execute(
					status -> candidateFinder.find(workspaceId.get(), documentId));
			LlmJudge.Result judged = llmJudge.judge(documentId, found.selection().pairs());
			Counts counts = transaction.execute(status -> store(documentId, found, judged));
			log.info("Document {} conflicts detected: {} open, {} dismissed automatically ({} candidates, {} skipped "
					+ "by rule, {} judged, {} judge failures, {} not judged) in {} ms; status REVIEW_REQUIRED",
					documentId, counts.open, counts.dismissed, found.selection().candidates(),
					found.selection().skippedTotal(), judged.judged(), judged.failed(), judged.notJudged(),
					(System.nanoTime() - started) / 1_000_000);
			return true;
		}
		catch (Exception ex) {
			log.error("Document {} conflict detection failed unexpectedly", documentId, ex);
			failureRecorder.fail(documentId, UNEXPECTED, AuditEventType.CONFLICT_DETECTION_FAILED);
		}
		return false;
	}

	private Optional<Long> load(long documentId) {
		Document document = documentRepository.findById(documentId).orElse(null);
		if (document == null) {
			log.warn("Document {} not found; skipping conflict detection", documentId);
			return Optional.empty();
		}
		if (document.getStatus() != DocumentStatus.PROCESSING) {
			log.warn("Document {} is {}; skipping conflict detection", documentId, document.getStatus());
			return Optional.empty();
		}
		return Optional.of(document.getWorkspace().getId());
	}

	private Counts store(long documentId, CandidateFinder.Result found, LlmJudge.Result judged) {
		Document document = documentRepository.findById(documentId).orElseThrow();
		if (document.getStatus() != DocumentStatus.PROCESSING) {
			throw new IllegalStateException("Document " + documentId + " changed status during conflict detection");
		}
		Instant now = Instant.now(clock);
		Counts counts = new Counts();
		List<Conflict> conflicts = new ArrayList<>();
		for (LlmJudge.JudgedPair judgedPair : judged.pairs()) {
			ConflictStatus status = status(judgedPair);
			CandidatePair pair = judgedPair.pair();
			conflicts.add(new Conflict(document, factRepository.getReferenceById(pair.fact().id()),
					factRepository.getReferenceById(pair.other().id()), pair.scope(), judgedPair.category(),
					judgedPair.confidence(), judgedPair.rationale(),
					BigDecimal.valueOf(pair.similarity()).setScale(3, RoundingMode.HALF_UP), judgedPair.method(),
					judgedPair.promptVersion(), judgedPair.model(), status, now));
			counts.add(status, pair.scope());
		}
		conflictRepository.saveAll(conflicts);
		document.markReviewRequired();

		CandidateSelection.Result selection = found.selection();
		Map<SkipReason, Integer> ordered = new EnumMap<>(SkipReason.class);
		ordered.putAll(selection.skipped());
		Map<String, Integer> skippedByReason = new LinkedHashMap<>();
		ordered.forEach((reason, n) -> skippedByReason.put(reason.name(), n));
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("factsChecked", found.documentFacts().size());
		payload.put("poolSize", found.poolSize());
		payload.put("commonTerms", found.commonTerms());
		payload.put("documentCommonTerms", found.documentCommonTerms());
		payload.put("candidates", selection.candidates());
		payload.put("skippedByRule", selection.skippedTotal());
		payload.put("skippedByReason", skippedByReason);
		payload.put("judged", judged.judged());
		payload.put("judgeBatches", judged.batches());
		payload.put("judgeFailed", judged.failed());
		payload.put("notJudged", judged.notJudged());
		payload.put("open", counts.open);
		payload.put("autoDismissed", counts.dismissed);
		payload.put("crossDocument", counts.crossDocument);
		payload.put("withinDocument", counts.withinDocument);
		payload.put("inputTokens", judged.inputTokens());
		payload.put("outputTokens", judged.outputTokens());
		payload.put("cacheHits", judged.cacheHits());
		auditService.record(document.getWorkspace(), document, TextExtractionService.SYSTEM_ACTOR,
				AuditEventType.CONFLICTS_DETECTED, payload);
		return counts;
	}

	/**
	 * NOT_A_CONFLICT with enough confidence is dismissed automatically (visible, re-openable, not blocking);
	 * everything else is open for the analyst.
	 */
	private ConflictStatus status(LlmJudge.JudgedPair pair) {
		return pair.category() == ConflictCategory.NOT_A_CONFLICT && pair.confidence() != null
				&& pair.confidence().compareTo(autoDismissMinConfidence) >= 0
						? ConflictStatus.AUTO_DISMISSED
						: ConflictStatus.OPEN;
	}

	private static final class Counts {

		int open;
		int dismissed;
		int crossDocument;
		int withinDocument;

		void add(ConflictStatus status, ConflictScope scope) {
			if (status == ConflictStatus.AUTO_DISMISSED) {
				dismissed++;
			}
			else {
				open++;
			}
			if (scope == ConflictScope.CROSS_DOCUMENT) {
				crossDocument++;
			}
			else {
				withinDocument++;
			}
		}
	}
}
