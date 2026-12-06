package com.manish.consistency.model.audit;

/**
 * Kinds of event recorded in the audit log.
 */
public enum AuditEventType {
	DOCUMENT_UPLOADED,
	DOCUMENT_EXTRACTED,
	DOCUMENT_FAILED,
	FACTS_EXTRACTED,
	FACT_EXTRACTION_FAILED,
	CONFLICTS_DETECTED,
	CONFLICT_DETECTION_FAILED
}
