package com.manish.consistency.service.document;

/**
 * Published inside the upload transaction; handled after it commits to start text extraction.
 */
public record DocumentUploadedEvent(long documentId) {
}
