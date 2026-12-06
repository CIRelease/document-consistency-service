package com.manish.consistency.model.audit;

import java.time.Instant;
import java.util.Objects;

import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.workspace.Workspace;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One append-only entry in the audit log. Never updated or deleted.
 */
@Entity
@Immutable
@Table(name = "audit_event")
public class AuditEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "workspace_id", nullable = false)
	private Workspace workspace;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "document_id")
	private Document document;

	/** The conflict the event concerns (CONFLICT_RESOLVED), or {@code null}; the foreign key is in V1. */
	@Column(name = "conflict_id")
	private Long conflictId;

	@Enumerated(EnumType.STRING)
	@Column(name = "event_type", nullable = false, length = 64)
	private AuditEventType eventType;

	@Column(nullable = false)
	private String actor;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "payload")
	private String payload;

	@Column(name = "occurred_at", nullable = false)
	private Instant occurredAt;

	protected AuditEvent() {
	}

	public AuditEvent(Workspace workspace, Document document, AuditEventType eventType, String actor,
			String payload, Instant occurredAt) {
		this(workspace, document, null, eventType, actor, payload, occurredAt);
	}

	/** An event about one conflict of the document. */
	public AuditEvent(Workspace workspace, Document document, Long conflictId, AuditEventType eventType,
			String actor, String payload, Instant occurredAt) {
		this.workspace = Objects.requireNonNull(workspace);
		this.document = document;
		this.conflictId = conflictId;
		this.eventType = Objects.requireNonNull(eventType);
		this.actor = Objects.requireNonNull(actor);
		this.payload = payload;
		this.occurredAt = Objects.requireNonNull(occurredAt);
	}

	public Long getId() {
		return id;
	}

	public Long getConflictId() {
		return conflictId;
	}

	public Workspace getWorkspace() {
		return workspace;
	}

	public Document getDocument() {
		return document;
	}

	public AuditEventType getEventType() {
		return eventType;
	}

	public String getActor() {
		return actor;
	}

	/** The payload as a JSON object string, or {@code null}. */
	public String getPayload() {
		return payload;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}
}
