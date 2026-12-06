package com.manish.consistency.service.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.manish.consistency.dto.AuditEventResponse;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.workspace.Workspace;
import com.manish.consistency.repository.AuditEventRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Append-only audit log. Events are recorded in the caller's transaction, so they commit or roll back with the
 * change they describe. There are deliberately no update or delete operations.
 */
@Service
public class AuditService {

	/** Maximum number of events returned by {@link #recentEvents(long)}. */
	public static final int RECENT_LIMIT = 200;

	private final AuditEventRepository auditEventRepository;
	private final JsonMapper jsonMapper;
	private final Clock clock;

	public AuditService(AuditEventRepository auditEventRepository, JsonMapper jsonMapper, Clock clock) {
		this.auditEventRepository = auditEventRepository;
		this.jsonMapper = jsonMapper;
		this.clock = clock;
	}

	/**
	 * Records an event.
	 *
	 * @param document the document the event concerns, or {@code null}
	 * @param payload  small JSON-serialisable details; never document text
	 */
	@Transactional
	public void record(Workspace workspace, Document document, String actor, AuditEventType eventType,
			Map<String, Object> payload) {
		record(workspace, document, null, actor, eventType, payload);
	}

	/**
	 * Records an event about one conflict of a document.
	 *
	 * @param conflictId the conflict, or {@code null}
	 * @param payload    small JSON-serialisable details: ids, enums and counts, never document text
	 */
	@Transactional
	public void record(Workspace workspace, Document document, Long conflictId, String actor,
			AuditEventType eventType, Map<String, Object> payload) {
		String json = payload == null || payload.isEmpty() ? null : jsonMapper.writeValueAsString(payload);
		auditEventRepository.save(new AuditEvent(workspace, document, conflictId, eventType, actor, json,
				Instant.now(clock)));
	}

	/** The newest events in the workspace, newest first, at most {@value #RECENT_LIMIT}. */
	@Transactional(readOnly = true)
	public List<AuditEventResponse> recentEvents(long workspaceId) {
		return auditEventRepository.findRecent(workspaceId, Limit.of(RECENT_LIMIT)).stream()
				.map(this::toResponse)
				.toList();
	}

	private AuditEventResponse toResponse(AuditEvent event) {
		Document document = event.getDocument();
		return new AuditEventResponse(event.getId(), event.getOccurredAt(), event.getActor(), event.getEventType(),
				document == null ? null : document.getId(),
				document == null ? null : document.getOriginalFilename(),
				readPayload(event.getPayload()));
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> readPayload(String json) {
		return json == null ? Map.of() : jsonMapper.readValue(json, Map.class);
	}
}
