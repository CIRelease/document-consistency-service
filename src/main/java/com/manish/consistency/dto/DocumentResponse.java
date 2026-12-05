package com.manish.consistency.dto;

import java.time.Instant;

import com.manish.consistency.model.Document;
import com.manish.consistency.model.DocumentStatus;
import com.manish.consistency.model.FileFormat;

/**
 * A document as shown to API clients and pages. {@code failureReason} is set only when the status is FAILED.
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
		Instant decidedAt) {

	public static DocumentResponse from(Document document) {
		return new DocumentResponse(document.getId(), document.getOriginalFilename(), document.getFileFormat(),
				document.getSizeBytes(), document.getStatus(), document.getFailureReason(), document.getUploadedBy(),
				document.getUploadedAt(), document.getDecidedBy(), document.getDecidedAt());
	}
}
