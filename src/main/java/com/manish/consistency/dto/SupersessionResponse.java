package com.manish.consistency.dto;

/**
 * Some facts of a document were superseded by facts of a later accepted document.
 *
 * @param documentId       the later document
 * @param documentFilename its original filename
 * @param factCount        how many facts of this document it superseded
 */
public record SupersessionResponse(long documentId, String documentFilename, long factCount) {
}
