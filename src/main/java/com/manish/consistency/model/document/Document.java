package com.manish.consistency.model.document;

import java.time.Instant;
import java.util.Objects;

import com.manish.consistency.exception.InvalidStateException;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * An uploaded file and its review status. The column {@code active_sha256} is computed by MySQL and is
 * deliberately not mapped.
 */
@Entity
@Table(name = "document")
public class Document {

	/** Column size limit from V1__init.sql. */
	public static final int MAX_FAILURE_REASON_LENGTH = 1000;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "workspace_id", nullable = false, updatable = false)
	private Workspace workspace;

	@Column(name = "original_filename", nullable = false, updatable = false)
	private String originalFilename;

	@Enumerated(EnumType.STRING)
	@Column(name = "file_format", nullable = false, updatable = false, length = 8)
	private FileFormat fileFormat;

	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(nullable = false, updatable = false, length = 64)
	private String sha256;

	@Column(name = "size_bytes", nullable = false, updatable = false)
	private long sizeBytes;

	@Column(name = "storage_path", nullable = false, updatable = false, length = 512)
	private String storagePath;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 32)
	private DocumentStatus status;

	@Column(name = "failure_reason", length = MAX_FAILURE_REASON_LENGTH)
	private String failureReason;

	@Column(name = "uploaded_by", nullable = false, updatable = false)
	private String uploadedBy;

	@Column(name = "uploaded_at", nullable = false, updatable = false)
	private Instant uploadedAt;

	@Column(name = "decided_by", length = 100)
	private String decidedBy;

	@Column(name = "decided_at")
	private Instant decidedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Document() {
	}

	/** A newly uploaded document, in status UPLOADED. */
	public Document(Workspace workspace, String originalFilename, FileFormat fileFormat, String sha256,
			long sizeBytes, String storagePath, String uploadedBy, Instant uploadedAt) {
		this.workspace = Objects.requireNonNull(workspace);
		this.originalFilename = Objects.requireNonNull(originalFilename);
		this.fileFormat = Objects.requireNonNull(fileFormat);
		this.sha256 = Objects.requireNonNull(sha256);
		this.sizeBytes = sizeBytes;
		this.storagePath = Objects.requireNonNull(storagePath);
		this.uploadedBy = Objects.requireNonNull(uploadedBy);
		this.uploadedAt = Objects.requireNonNull(uploadedAt);
		this.status = DocumentStatus.UPLOADED;
	}

	/** UPLOADED → PROCESSING, when text extraction starts. */
	public void startProcessing() {
		requireStatus(DocumentStatus.UPLOADED);
		this.status = DocumentStatus.PROCESSING;
	}

	/** PROCESSING → REVIEW_REQUIRED, once conflict detection has finished (even with no conflicts). */
	public void markReviewRequired() {
		requireStatus(DocumentStatus.PROCESSING);
		this.status = DocumentStatus.REVIEW_REQUIRED;
	}

	/** UPLOADED or PROCESSING → FAILED, with a short reason shown to analysts. */
	public void markFailed(String reason) {
		requireStatus(DocumentStatus.UPLOADED, DocumentStatus.PROCESSING);
		this.status = DocumentStatus.FAILED;
		String text = Objects.requireNonNull(reason);
		this.failureReason = text.length() > MAX_FAILURE_REASON_LENGTH
				? text.substring(0, MAX_FAILURE_REASON_LENGTH - 1) + "…"
				: text;
	}

	private void requireStatus(DocumentStatus... allowed) {
		for (DocumentStatus candidate : allowed) {
			if (status == candidate) {
				return;
			}
		}
		throw new InvalidStateException("Document " + id + " is " + status + "; this change is not allowed.");
	}

	public Long getId() {
		return id;
	}

	public Workspace getWorkspace() {
		return workspace;
	}

	public String getOriginalFilename() {
		return originalFilename;
	}

	public FileFormat getFileFormat() {
		return fileFormat;
	}

	public String getSha256() {
		return sha256;
	}

	public long getSizeBytes() {
		return sizeBytes;
	}

	public String getStoragePath() {
		return storagePath;
	}

	public DocumentStatus getStatus() {
		return status;
	}

	public String getFailureReason() {
		return failureReason;
	}

	public String getUploadedBy() {
		return uploadedBy;
	}

	public Instant getUploadedAt() {
		return uploadedAt;
	}

	public String getDecidedBy() {
		return decidedBy;
	}

	public Instant getDecidedAt() {
		return decidedAt;
	}

	public Long getVersion() {
		return version;
	}
}
