package com.manish.consistency.dto;

import java.time.Instant;
import java.util.Map;

import com.manish.consistency.model.audit.AuditEventType;

/**
 * An audit log entry. {@code documentId} and {@code documentFilename} are null for events not tied to a document.
 */
public record AuditEventResponse(
		long id,
		Instant occurredAt,
		String actor,
		AuditEventType eventType,
		Long documentId,
		String documentFilename,
		Map<String, Object> payload) {
}
