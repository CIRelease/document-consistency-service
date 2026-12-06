package com.manish.consistency.model.fact;

/**
 * What kind of statement a fact is. Assigned by the LLM (or by a format rule for spreadsheet cells), so it is the
 * least reliable field of a fact: shown to analysts and used as a soft signal, never as a lookup key.
 */
public enum FactCategory {
	/** Money amounts: revenue, costs, fees, prices, budgets. */
	FINANCIAL,
	/** Dates and deadlines: effective dates, due dates, review dates. */
	DATE_DEADLINE,
	/** Terms of a contract or agreement: length, notice, renewal, payment terms. */
	CONTRACT_TERM,
	/** Policies and their rules. */
	POLICY_RULE,
	/** Who holds a role or is responsible for something. */
	ROLE_RESPONSIBILITY,
	/** Number of people: staff, employees, FTE. */
	HEADCOUNT,
	/** Thresholds, limits, targets and caps. */
	THRESHOLD_LIMIT,
	/** Anything else that is officially stated. */
	OTHER
}
