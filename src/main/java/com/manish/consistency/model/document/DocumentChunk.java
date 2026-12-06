package com.manish.consistency.model.document;

import java.util.Objects;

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

/**
 * One locatable piece of a document's text: a PDF page (or part of one), a DOCX paragraph or table row, or a
 * spreadsheet row. Immutable once stored.
 */
@Entity
@Immutable
@Table(name = "document_chunk")
public class DocumentChunk {

	/** Column size limits from V1__init.sql. */
	public static final int MAX_LABEL_LENGTH = 255;
	public static final int MAX_HEADING_LENGTH = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "document_id", nullable = false)
	private Document document;

	@Column(nullable = false)
	private int seq;

	@Enumerated(EnumType.STRING)
	@Column(name = "location_type", nullable = false, length = 16)
	private LocationType locationType;

	@Column(name = "location_label", nullable = false, length = MAX_LABEL_LENGTH)
	private String locationLabel;

	@Column(length = MAX_HEADING_LENGTH)
	private String heading;

	@Column(nullable = false, columnDefinition = "mediumtext")
	private String text;

	protected DocumentChunk() {
	}

	public DocumentChunk(Document document, int seq, LocationType locationType, String locationLabel, String heading,
			String text) {
		this.document = Objects.requireNonNull(document);
		this.seq = seq;
		this.locationType = Objects.requireNonNull(locationType);
		this.locationLabel = Objects.requireNonNull(locationLabel);
		this.heading = heading;
		this.text = Objects.requireNonNull(text);
	}

	public Long getId() {
		return id;
	}

	public Document getDocument() {
		return document;
	}

	public int getSeq() {
		return seq;
	}

	public LocationType getLocationType() {
		return locationType;
	}

	public String getLocationLabel() {
		return locationLabel;
	}

	public String getHeading() {
		return heading;
	}

	public String getText() {
		return text;
	}
}
