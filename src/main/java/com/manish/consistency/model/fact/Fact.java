package com.manish.consistency.model.fact;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentChunk;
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

/**
 * One statement found in a document, with its exact location (chunk and quote) and its normalised value. Everything
 * except the status (and, once superseded, the link to its replacement) is fixed once stored; facts are never deleted.
 */
@Entity
@Table(name = "fact")
public class Fact {

	/** Column size limits from V4__replace_fact_table.sql. */
	public static final int MAX_LABEL_LENGTH = 255;
	public static final int MAX_VALUE_TEXT_LENGTH = 1000;
	public static final int MAX_UNIT_LENGTH = 32;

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
	@JoinColumn(name = "chunk_id", nullable = false, updatable = false)
	private DocumentChunk chunk;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 32)
	private FactCategory category;

	@Column(nullable = false, updatable = false, length = MAX_LABEL_LENGTH)
	private String entity;

	@Column(nullable = false, updatable = false, length = MAX_LABEL_LENGTH)
	private String attribute;

	@Column(name = "attribute_key", nullable = false, updatable = false, length = MAX_LABEL_LENGTH)
	private String attributeKey;

	@Column(updatable = false, length = MAX_LABEL_LENGTH)
	private String qualifier;

	@Column(name = "value_text", nullable = false, updatable = false, length = MAX_VALUE_TEXT_LENGTH)
	private String valueText;

	@Enumerated(EnumType.STRING)
	@Column(name = "value_type", nullable = false, updatable = false, length = 16)
	private FactValueType valueType;

	@Column(name = "value_number", updatable = false, precision = 20, scale = 6)
	private BigDecimal valueNumber;

	@Column(name = "value_unit", updatable = false, length = MAX_UNIT_LENGTH)
	private String valueUnit;

	@Column(name = "value_date", updatable = false)
	private LocalDate valueDate;

	@Column(name = "duration_months", updatable = false, precision = 8, scale = 2)
	private BigDecimal durationMonths;

	@Column(nullable = false, updatable = false, columnDefinition = "text")
	private String quote;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 16)
	private FactSource source;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private FactStatus status;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "superseded_by_fact_id")
	private Fact supersededBy;

	@Column(name = "prompt_version", updatable = false, length = 64)
	private String promptVersion;

	@Column(updatable = false, length = 64)
	private String model;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected Fact() {
	}

	/**
	 * A new fact in status PENDING.
	 *
	 * @param chunk         one of the document's chunks
	 * @param promptVersion prompt version and model that found the fact; {@code null} for spreadsheet facts
	 */
	public Fact(Document document, DocumentChunk chunk, FactCategory category, String entity, String attribute,
			String attributeKey, String qualifier, FactValue value, String quote, FactSource source,
			String promptVersion, String model, Instant createdAt) {
		this.document = Objects.requireNonNull(document);
		this.workspace = document.getWorkspace();
		this.chunk = Objects.requireNonNull(chunk);
		this.category = Objects.requireNonNull(category);
		this.entity = Objects.requireNonNull(entity);
		this.attribute = Objects.requireNonNull(attribute);
		this.attributeKey = Objects.requireNonNull(attributeKey);
		this.qualifier = qualifier;
		this.valueText = value.text();
		this.valueType = value.type();
		this.valueNumber = value.number();
		this.valueUnit = value.unit();
		this.valueDate = value.date();
		this.durationMonths = value.durationMonths();
		this.quote = Objects.requireNonNull(quote);
		this.source = Objects.requireNonNull(source);
		this.promptVersion = promptVersion;
		this.model = model;
		this.createdAt = Objects.requireNonNull(createdAt);
		this.status = FactStatus.PENDING;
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

	public DocumentChunk getChunk() {
		return chunk;
	}

	public FactCategory getCategory() {
		return category;
	}

	public String getEntity() {
		return entity;
	}

	public String getAttribute() {
		return attribute;
	}

	public String getAttributeKey() {
		return attributeKey;
	}

	public String getQualifier() {
		return qualifier;
	}

	public FactValue getValue() {
		return new FactValue(valueType, valueText, valueNumber, valueUnit, valueDate, durationMonths);
	}

	public String getQuote() {
		return quote;
	}

	public FactSource getSource() {
		return source;
	}

	public FactStatus getStatus() {
		return status;
	}

	/** The fact that replaced this one, when SUPERSEDED. */
	public Fact getSupersededBy() {
		return supersededBy;
	}

	/** PENDING → CURRENT, when its document is accepted. */
	public void accept() {
		requireStatus(FactStatus.PENDING);
		this.status = FactStatus.CURRENT;
	}

	/** PENDING → INCORRECT, when its document is accepted with a resolution that rejects this fact. */
	public void markIncorrect() {
		requireStatus(FactStatus.PENDING);
		this.status = FactStatus.INCORRECT;
	}

	/** CURRENT → SUPERSEDED, replaced by a fact of a newly accepted document. */
	public void supersede(Fact newer) {
		requireStatus(FactStatus.CURRENT);
		this.supersededBy = Objects.requireNonNull(newer);
		this.status = FactStatus.SUPERSEDED;
	}

	private void requireStatus(FactStatus expected) {
		if (status != expected) {
			throw new InvalidStateException("Fact " + id + " is " + status + "; expected " + expected + ".");
		}
	}

	public String getPromptVersion() {
		return promptVersion;
	}

	public String getModel() {
		return model;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}
}
