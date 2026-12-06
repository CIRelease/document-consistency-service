package com.manish.consistency.service.conflict;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.repository.ConflictRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.workspace.AnalystNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records the analyst's decision on a conflict, while its document is in review. The decision can be changed any
 * number of times before the document is decided; every change is audited. Resolving changes no fact: the effects
 * apply when the document is accepted (see {@link ResolutionEffects}).
 */
@Service
public class ConflictResolutionService {

	private static final Logger log = LoggerFactory.getLogger(ConflictResolutionService.class);

	private final ConflictRepository conflictRepository;
	private final AuditService auditService;
	private final Clock clock;

	public ConflictResolutionService(ConflictRepository conflictRepository, AuditService auditService, Clock clock) {
		this.conflictRepository = conflictRepository;
		this.auditService = auditService;
		this.clock = clock;
	}

	/**
	 * @throws InvalidRequestException   if the analyst name is invalid, the resolution does not suit the conflict's
	 *                                   scope, the kept fact is missing or not one of the pair, or the note is too
	 *                                   long (400)
	 * @throws ResourceNotFoundException if the conflict does not exist (404)
	 * @throws InvalidStateException     if the document is not in review (409)
	 */
	@Transactional
	public ConflictResponse resolve(long conflictId, ResolutionRequest request, String analystName) {
		String analyst = AnalystNames.normalise(analystName);
		// Locked first, so an accept or reject of the document finishes before this reads the document's status.
		Conflict conflict = conflictRepository.findByIdForUpdate(conflictId)
				.orElseThrow(() -> new ResourceNotFoundException("Conflict " + conflictId + " was not found."));
		Document document = conflict.getDocument();
		if (document.getStatus() != DocumentStatus.REVIEW_REQUIRED) {
			throw new InvalidStateException("Document " + document.getId() + " is " + document.getStatus()
					+ "; conflicts can be resolved only while the document is in review.");
		}
		ConflictResolution resolution = request.resolution();
		if (resolution == null) {
			throw new InvalidRequestException("Choose a resolution.");
		}
		if (!resolution.allowedFor(conflict.getScope())) {
			throw new InvalidRequestException(resolution + " cannot be used for a conflict "
					+ (conflict.getScope() == ConflictScope.CROSS_DOCUMENT ? "against the repository."
							: "within the document."));
		}
		Fact kept = keptFact(conflict, resolution, request.factId());
		String note = note(request.note());

		ConflictResolution previous = conflict.getResolution();
		conflict.resolve(resolution, kept, note, analyst, Instant.now(clock));
		conflictRepository.flush();

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("resolution", resolution.name());
		payload.put("previousResolution", previous == null ? null : previous.name());
		payload.put("scope", conflict.getScope().name());
		if (kept != null) {
			payload.put("keptFactId", kept.getId());
		}
		auditService.record(document.getWorkspace(), document, conflict.getId(), analyst,
				AuditEventType.CONFLICT_RESOLVED, payload);
		log.info("Conflict {} of document {} resolved: {}{}", conflict.getId(), document.getId(), resolution,
				previous == null ? "" : " (was " + previous + ")");
		return ConflictResponse.from(conflict);
	}

	private static Fact keptFact(Conflict conflict, ConflictResolution resolution, Long factId) {
		if (resolution != ConflictResolution.KEEP_THIS) {
			if (factId != null) {
				throw new InvalidRequestException("factId is used only with KEEP_THIS.");
			}
			return null;
		}
		if (factId == null) {
			throw new InvalidRequestException("KEEP_THIS needs the factId of the fact to keep.");
		}
		if (factId.equals(conflict.getFact().getId())) {
			return conflict.getFact();
		}
		if (factId.equals(conflict.getOtherFact().getId())) {
			return conflict.getOtherFact();
		}
		throw new InvalidRequestException("Fact " + factId + " is not one of the two facts of this conflict.");
	}

	/** Trimmed, {@code null} when blank, at most {@value ResolutionRequest#MAX_NOTE_LENGTH} characters. */
	private static String note(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String note = raw.strip();
		if (note.length() > ResolutionRequest.MAX_NOTE_LENGTH) {
			throw new InvalidRequestException("The note can be at most " + ResolutionRequest.MAX_NOTE_LENGTH
					+ " characters.");
		}
		return note;
	}
}
