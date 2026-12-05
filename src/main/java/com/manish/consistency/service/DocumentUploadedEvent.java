package com.manish.consistency.service;

/**
 * Published inside the upload transaction; handled after it commits to start text extraction.
 */
public record DocumentUploadedEvent(long documentId) {
}
