package com.manish.consistency.dto;

import com.manish.consistency.model.document.Document;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Why the analyst rejects a document: required, at most {@value Document#MAX_REJECT_REASON_LENGTH} characters.
 */
public record RejectRequest(@NotBlank @Size(max = Document.MAX_REJECT_REASON_LENGTH) String reason) {
}
