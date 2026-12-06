package com.manish.consistency.dto;

import java.time.Instant;

import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.FileFormat;

/**
 * A document as shown to API clients and pages. {@code failureReason} is set only when the status is FAILED, and
 * {@code rejectReason} only when it is REJECTED.
 */
public record DocumentResponse(
		long id,
		String originalFilename,
		FileFormat fileFormat,
		long sizeBytes,
		DocumentStatus status,
		String failureReason,
		String uploadedBy,
		Instant uploadedAt,
		String decidedBy,
		Instant decidedAt,
		String rejectReason) {

	public static DocumentResponse from(Document document) {
		return new DocumentResponse(document.getId(), document.getOriginalFilename(), document.getFileFormat(),
				document.getSizeBytes(), document.getStatus(), document.getFailureReason(), document.getUploadedBy(),
				document.getUploadedAt(), document.getDecidedBy(), document.getDecidedAt(),
				document.getRejectReason());
	}
}
