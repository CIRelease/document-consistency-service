package com.manish.consistency.service.document;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.repository.ConflictRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.conflict.ResolutionEffects;
import com.manish.consistency.service.workspace.AnalystNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The analyst's decision on a document in review. Each decision is one transaction: everything applies or nothing
 * does. Stored files are never touched; only fact, conflict and document statuses change.
 * <ul>
 * <li><b>Accept</b>: allowed only when no conflict is OPEN (pairs the judge never assessed included) and the
 * resolutions agree. The document's facts become CURRENT, or INCORRECT if a resolution rejected them; facts
 * replaced by KEEP_NEW become SUPERSEDED, linked to their replacement.</li>
 * <li><b>Reject</b>: needs a reason. The document's facts become DISCARDED and its open conflicts CLOSED; the
 * repository is untouched.</li>
 * </ul>
 */
@Service
public class DocumentDecisionService {

	private static final Logger log = LoggerFactory.getLogger(DocumentDecisionService.class);

	private final DocumentRepository documentRepository;
	private final FactRepository factRepository;
	private final ConflictRepository conflictRepository;
	private final AuditService auditService;
	private final Clock clock;

	public DocumentDecisionService(DocumentRepository documentRepository, FactRepository factRepository,
			ConflictRepository conflictRepository, AuditService auditService, Clock clock) {
		this.documentRepository = documentRepository;
		this.factRepository = factRepository;
		this.conflictRepository = conflictRepository;
		this.auditService = auditService;
		this.clock = clock;
	}

	/**
	 * @throws InvalidRequestException   if the analyst name is invalid (400)
	 * @throws ResourceNotFoundException if the document does not exist (404)
	 * @throws InvalidStateException     if the document is not in review, a conflict is still open, the resolutions
	 *                                   contradict each other, or a fact to be superseded is no longer current (409)
	 */
	@Transactional
	public DocumentResponse accept(long documentId, String analystName) {
		String analyst = AnalystNames.normalise(analystName);
		Document document = inReview(documentId, "accepted");
		List<Conflict> conflicts = conflictRepository.findByDocumentIdForUpdate(documentId);
		ResolutionEffects.Result effects = ResolutionEffects.of(
				conflicts.stream().map(ResolutionEffects.Decision::from).toList());
		if (effects.open() > 0) {
			throw new InvalidStateException(openMessage(effects));
		}
		if (!effects.consistent()) {
			throw new InvalidStateException("The resolutions of conflicts "
					+ effects.inconsistentConflicts().stream().map(String::valueOf).collect(Collectors.joining(", "))
					+ " both keep and reject the same fact. Change one of them, then accept again.");
		}

		List<Fact> replaced = effects.supersededBy().isEmpty() ? List.of()
				: factRepository.findByIdInForUpdate(effects.supersededBy().keySet());
		for (Fact existing : replaced) {
			if (existing.getStatus() != FactStatus.CURRENT) {
				throw new InvalidStateException("Fact " + existing.getId() + " in "
						+ existing.getDocument().getOriginalFilename() + " is no longer current: another document "
						+ "changed it after this review started. Review the conflict again, then accept.");
			}
		}

		Map<Long, Fact> facts = factRepository.findByDocumentIdAndStatus(documentId, FactStatus.PENDING).stream()
				.collect(Collectors.toMap(Fact::getId, Function.identity()));
		int current = 0;
		int incorrect = 0;
		for (Fact fact : facts.values()) {
			if (effects.incorrect().contains(fact.getId())) {
				fact.markIncorrect();
				incorrect++;
			}
			else {
				fact.accept();
				current++;
			}
		}
		for (Fact existing : replaced) {
			existing.supersede(facts.get(effects.supersededBy().get(existing.getId())));
		}
		document.accept(analyst, Instant.now(clock));
		documentRepository.flush();

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("factsCurrent", current);
		payload.put("factsIncorrect", incorrect);
		payload.put("factsSuperseded", replaced.size());
		payload.put("conflicts", conflicts.size());
		auditService.record(document.getWorkspace(), document, analyst, AuditEventType.DOCUMENT_ACCEPTED, payload);
		log.info("Document {} accepted: {} facts current, {} incorrect, {} repository facts superseded", documentId,
				current, incorrect, replaced.size());
		return DocumentResponse.from(document);
	}

	/**
	 * @throws InvalidRequestException   if the analyst name or the reason is invalid (400)
	 * @throws ResourceNotFoundException if the document does not exist (404)
	 * @throws InvalidStateException     if the document is not in review (409)
	 */
	@Transactional
	public DocumentResponse reject(long documentId, String reason, String analystName) {
		String analyst = AnalystNames.normalise(analystName);
		String text = reason == null ? "" : reason.strip();
		if (text.isEmpty() || text.length() > Document.MAX_REJECT_REASON_LENGTH) {
			throw new InvalidRequestException("Give a reason of 1 to " + Document.MAX_REJECT_REASON_LENGTH
					+ " characters.");
		}
		inReview(documentId, "rejected");
		// The bulk update clears the persistence context, so the document and conflicts are loaded after it.
		int discarded = factRepository.updateStatusByDocument(documentId, FactStatus.PENDING, FactStatus.DISCARDED);
		Document document = documentRepository.findById(documentId).orElseThrow();
		int closed = 0;
		for (Conflict conflict : conflictRepository.findByDocumentIdForUpdate(documentId)) {
			if (conflict.getStatus() == ConflictStatus.OPEN) {
				conflict.close();
				closed++;
			}
		}
		document.reject(analyst, text, Instant.now(clock));
		documentRepository.flush();

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("factsDiscarded", discarded);
		payload.put("conflictsClosed", closed);
		auditService.record(document.getWorkspace(), document, analyst, AuditEventType.DOCUMENT_REJECTED, payload);
		log.info("Document {} rejected: {} facts discarded, {} open conflicts closed", documentId, discarded, closed);
		return DocumentResponse.from(document);
	}

	private Document inReview(long documentId, String decision) {
		Document document = documentRepository.findById(documentId)
				.orElseThrow(() -> new ResourceNotFoundException("Document " + documentId + " was not found."));
		if (document.getStatus() != DocumentStatus.REVIEW_REQUIRED) {
			throw new InvalidStateException("Document " + documentId + " is "
					+ document.getStatus().name().replace('_', ' ') + "; only a document in review can be " + decision
					+ ".");
		}
		return document;
	}

	/** "3 conflicts still open (1 not assessed by the judge). Resolve them before accepting." */
	static String openMessage(ResolutionEffects.Result effects) {
		String count = effects.open() == 1 ? "1 conflict is" : effects.open() + " conflicts are";
		String unjudged = effects.openUnjudged() == 0 ? ""
				: " (" + effects.openUnjudged() + " not assessed by the judge)";
		return count + " still open" + unjudged + ". Resolve them before accepting.";
	}
}
