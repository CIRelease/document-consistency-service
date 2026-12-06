package com.manish.consistency.model.conflict;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.fact.Fact;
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
import jakarta.persistence.Version;

/**
 * A pair of facts that may disagree, found while a document was processed, with the judge's proposal. The
 * generated columns {@code pair_low} and {@code pair_high} (the unique pair key) are computed by MySQL and are
 * deliberately not mapped. Never deleted.
 */
@Entity
@Table(name = "conflict")
public class Conflict {

	/** Column size limit from V5__fact_terms_and_conflicts.sql. */
	public static final int MAX_RATIONALE_LENGTH = 1000;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "workspace_id", nullable = false, updatable = false)
	private Workspace workspace;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "document_id", nullable = false, updatable = false)
	private Document document;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "fact_id", nullable = false, updatable = false)
	private Fact fact;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "other_fact_id", nullable = false, updatable = false)
	private Fact otherFact;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 16)
	private ConflictScope scope;

	@Enumerated(EnumType.STRING)
	@Column(name = "proposed_category", nullable = false, updatable = false, length = 32)
	private ConflictCategory proposedCategory;

	@Column(updatable = false, precision = 3, scale = 2)
	private BigDecimal confidence;

	@Column(nullable = false, updatable = false, length = MAX_RATIONALE_LENGTH)
	private String rationale;

	@Column(nullable = false, updatable = false, precision = 4, scale = 3)
	private BigDecimal similarity;

	@Enumerated(EnumType.STRING)
	@Column(name = "detection_method", nullable = false, updatable = false, length = 24)
	private DetectionMethod detectionMethod;

	@Column(name = "prompt_version", updatable = false, length = 64)
	private String promptVersion;

	@Column(updatable = false, length = 64)
	private String model;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private ConflictStatus status;

	@Enumerated(EnumType.STRING)
	@Column(length = 32)
	private ConflictResolution resolution;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "resolution_fact_id")
	private Fact resolutionFact;

	@Column(name = "decided_by", length = 100)
	private String decidedBy;

	@Column(name = "decided_at")
	private Instant decidedAt;

	@Column(length = 1000)
	private String note;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Conflict() {
	}

	/**
	 * A newly detected conflict.
	 *
	 * @param fact       a fact of the document under review
	 * @param otherFact  a CURRENT fact of another document, or another fact of the same document
	 * @param confidence the judge's confidence, or {@code null} when the pair was not judged
	 */
	public Conflict(Document document, Fact fact, Fact otherFact, ConflictScope scope,
			ConflictCategory proposedCategory, BigDecimal confidence, String rationale, BigDecimal similarity,
			DetectionMethod detectionMethod, String promptVersion, String model, ConflictStatus status,
			Instant createdAt) {
		this.document = Objects.requireNonNull(document);
		this.workspace = document.getWorkspace();
		this.fact = Objects.requireNonNull(fact);
		this.otherFact = Objects.requireNonNull(otherFact);
		this.scope = Objects.requireNonNull(scope);
		this.proposedCategory = Objects.requireNonNull(proposedCategory);
		this.confidence = confidence;
		String text = Objects.requireNonNull(rationale);
		this.rationale = text.length() > MAX_RATIONALE_LENGTH ? text.substring(0, MAX_RATIONALE_LENGTH - 1) + "…"
				: text;
		this.similarity = Objects.requireNonNull(similarity);
		this.detectionMethod = Objects.requireNonNull(detectionMethod);
		this.promptVersion = promptVersion;
		this.model = model;
		this.status = Objects.requireNonNull(status);
		this.createdAt = Objects.requireNonNull(createdAt);
	}

	/**
	 * Records (or replaces) the analyst's decision; status → RESOLVED. Changes no fact: the effects apply when the
	 * document is accepted. The caller checks that the resolution suits the scope and that the document is in review.
	 *
	 * @param keptFact the fact kept by KEEP_THIS (one of the pair), otherwise {@code null}
	 */
	public void resolve(ConflictResolution resolution, Fact keptFact, String note, String analyst, Instant now) {
		if (status == ConflictStatus.CLOSED) {
			throw new InvalidStateException("Conflict " + id + " is closed; it can no longer be resolved.");
		}
		this.resolution = Objects.requireNonNull(resolution);
		this.resolutionFact = resolution == ConflictResolution.KEEP_THIS ? Objects.requireNonNull(keptFact) : null;
		this.note = note;
		this.decidedBy = Objects.requireNonNull(analyst);
		this.decidedAt = Objects.requireNonNull(now);
		this.status = ConflictStatus.RESOLVED;
	}

	/** OPEN → CLOSED, when the document is rejected before the conflict was decided. */
	public void close() {
		if (status == ConflictStatus.OPEN) {
			this.status = ConflictStatus.CLOSED;
		}
	}

	public Long getId() {
		return id;
	}

	public Workspace getWorkspace() {
		return workspace;
	}

	public Document getDocument() {
		return document;
	}

	public Fact getFact() {
		return fact;
	}

	public Fact getOtherFact() {
		return otherFact;
	}

	public ConflictScope getScope() {
		return scope;
	}

	public ConflictCategory getProposedCategory() {
		return proposedCategory;
	}

	public BigDecimal getConfidence() {
		return confidence;
	}

	public String getRationale() {
		return rationale;
	}

	public BigDecimal getSimilarity() {
		return similarity;
	}

	public DetectionMethod getDetectionMethod() {
		return detectionMethod;
	}

	public String getPromptVersion() {
		return promptVersion;
	}

	public String getModel() {
		return model;
	}

	public ConflictStatus getStatus() {
		return status;
	}

	public ConflictResolution getResolution() {
		return resolution;
	}

	/** The fact kept by KEEP_THIS, otherwise {@code null}. */
	public Fact getResolutionFact() {
		return resolutionFact;
	}

	public String getDecidedBy() {
		return decidedBy;
	}

	public Instant getDecidedAt() {
		return decidedAt;
	}

	public String getNote() {
		return note;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Long getVersion() {
		return version;
	}
}
