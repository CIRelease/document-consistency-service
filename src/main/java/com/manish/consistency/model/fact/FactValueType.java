package com.manish.consistency.model.fact;

/**
 * How a fact's value is normalised. A value that code cannot parse as its claimed type is stored as {@link #TEXT}.
 */
public enum FactValueType {
	/** An amount, with an ISO currency code when one is stated. */
	MONEY,
	/** Percentage points, e.g. 12.5 for "12.5%". */
	PERCENT,
	/** A plain number, with an optional unit word. */
	NUMBER,
	/** A full calendar date. */
	DATE,
	/** A length of time or a frequency. */
	DURATION,
	/** Anything else, kept as written. */
	TEXT
}
