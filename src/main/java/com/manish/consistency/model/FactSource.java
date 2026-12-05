package com.manish.consistency.model;

/**
 * How a fact was found.
 */
public enum FactSource {
	/** Found by the LLM in prose, with its quote checked by code. */
	LLM,
	/** Read from spreadsheet cells by code. */
	SPREADSHEET
}
