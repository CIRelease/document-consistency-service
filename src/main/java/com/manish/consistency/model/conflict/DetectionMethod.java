package com.manish.consistency.model.conflict;

/**
 * How a conflict's proposed category was reached. Every conflict was first found by code (shared content words,
 * then the comparison rules).
 */
public enum DetectionMethod {
	/** The LLM judge gave a valid verdict. */
	LLM_JUDGE,
	/** The judge failed, was unavailable or gave an unusable verdict; stored as AMBIGUOUS for a person. */
	JUDGE_FAILED,
	/** Not sent to the judge because the per-document limit was reached; stored as AMBIGUOUS for a person. */
	NOT_JUDGED_LIMIT
}
