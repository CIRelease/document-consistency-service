package com.manish.consistency.dto;

import java.util.List;

/**
 * What still stands between a document in review and its acceptance.
 *
 * @param open                  conflicts still OPEN
 * @param unjudged              of those, the pairs the judge never assessed
 * @param inconsistentConflicts conflicts whose resolutions both keep and reject the same fact
 */
public record OpenConflictSummary(int open, int unjudged, List<Long> inconsistentConflicts) {

	public OpenConflictSummary {
		inconsistentConflicts = List.copyOf(inconsistentConflicts);
	}

	/** Whether nothing blocks an accept (the concurrency guard is checked only at accept). */
	public boolean canAccept() {
		return open == 0 && inconsistentConflicts.isEmpty();
	}
}
