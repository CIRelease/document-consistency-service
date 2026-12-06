package com.manish.consistency.model.fact;

/**
 * How a fact was found.
 */
public enum FactSource {
	/** Found by the LLM in prose, with its quote checked by code. */
	LLM,
	/** Read from spreadsheet cells by code. */
	SPREADSHEET
}
