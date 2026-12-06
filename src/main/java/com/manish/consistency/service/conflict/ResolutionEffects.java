package com.manish.consistency.service.conflict;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.manish.consistency.model.conflict.Conflict;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.conflict.DetectionMethod;

/**
 * What accepting a document would do, worked out from its conflicts. Pure logic; the caller applies it.
 * <ul>
 * <li>KEEP_NEW: the document's fact stands and the other (CURRENT) fact is superseded by it.</li>
 * <li>KEEP_EXISTING: the document's fact is incorrect.</li>
 * <li>KEEP_THIS: the kept fact stands and the other one is incorrect.</li>
 * <li>BOTH_VALID, NOT_A_CONFLICT, and pairs dismissed automatically: both facts stand.</li>
 * </ul>
 * Every fact of the document that is not incorrect becomes CURRENT. A fact that one resolution keeps and another
 * rejects makes the resolutions inconsistent, and the document cannot be accepted until one is changed.
 */
public final class ResolutionEffects {

	/** Detection methods for pairs the judge never assessed. */
	private static final Set<DetectionMethod> UNJUDGED = Set.of(DetectionMethod.JUDGE_FAILED,
			DetectionMethod.NOT_JUDGED_LIMIT);

	private ResolutionEffects() {
	}

	/**
	 * A conflict as far as acceptance is concerned.
	 *
	 * @param factId      the fact of the document under review
	 * @param otherFactId the other fact (CURRENT in the repository, or of the same document)
	 * @param keptFactId  the fact kept by KEEP_THIS, otherwise {@code null}
	 */
	public record Decision(long conflictId, ConflictScope scope, ConflictStatus status, DetectionMethod method,
			ConflictResolution resolution, long factId, long otherFactId, Long keptFactId) {

		public Decision {
			Objects.requireNonNull(scope, "scope");
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(method, "method");
		}

		/** Reads only ids from the associations, so the facts are not loaded. */
		public static Decision from(Conflict conflict) {
			return new Decision(conflict.getId(), conflict.getScope(), conflict.getStatus(),
					conflict.getDetectionMethod(), conflict.getResolution(), conflict.getFact().getId(),
					conflict.getOtherFact().getId(),
					conflict.getResolutionFact() == null ? null : conflict.getResolutionFact().getId());
		}
	}

	/**
	 * @param incorrect              facts of the document that a resolution rejects
	 * @param supersededBy           existing fact → the document's fact that replaces it (the lowest id when two
	 *                               resolutions replace the same fact)
	 * @param open                   conflicts still OPEN; any blocks acceptance
	 * @param openUnjudged           of those, the pairs the judge never assessed
	 * @param inconsistentConflicts  conflicts whose resolutions both keep and reject the same fact, in id order
	 */
	public record Result(Set<Long> incorrect, Map<Long, Long> supersededBy, int open, int openUnjudged,
			List<Long> inconsistentConflicts) {

		public Result {
			incorrect = Set.copyOf(incorrect);
			supersededBy = Map.copyOf(supersededBy);
			inconsistentConflicts = List.copyOf(inconsistentConflicts);
		}

		public boolean consistent() {
			return inconsistentConflicts.isEmpty();
		}
	}

	public static Result of(List<Decision> decisions) {
		Set<Long> incorrect = new HashSet<>();
		Set<Long> kept = new HashSet<>();
		Map<Long, Long> supersededBy = new TreeMap<>();
		int open = 0;
		int openUnjudged = 0;
		for (Decision d : decisions) {
			if (d.status() == ConflictStatus.OPEN) {
				open++;
				if (UNJUDGED.contains(d.method())) {
					openUnjudged++;
				}
				continue;
			}
			if (d.status() != ConflictStatus.RESOLVED || d.resolution() == null) {
				continue;
			}
			switch (d.resolution()) {
				case KEEP_NEW -> {
					kept.add(d.factId());
					supersededBy.merge(d.otherFactId(), d.factId(), Math::min);
				}
				case KEEP_EXISTING -> incorrect.add(d.factId());
				case KEEP_THIS -> {
					long keep = Objects.requireNonNull(d.keptFactId(), "KEEP_THIS without a kept fact");
					kept.add(keep);
					incorrect.add(keep == d.factId() ? d.otherFactId() : d.factId());
				}
				case BOTH_VALID, NOT_A_CONFLICT -> {
					// Both facts stand.
				}
			}
		}
		Set<Long> clash = new HashSet<>(kept);
		clash.retainAll(incorrect);
		Set<Long> inconsistent = new TreeSet<>();
		if (!clash.isEmpty()) {
			for (Decision d : decisions) {
				if (d.status() == ConflictStatus.RESOLVED && d.resolution() != null
						&& d.resolution() != ConflictResolution.BOTH_VALID
						&& d.resolution() != ConflictResolution.NOT_A_CONFLICT
						&& (clash.contains(d.factId()) || clash.contains(d.otherFactId()))) {
					inconsistent.add(d.conflictId());
				}
			}
		}
		return new Result(incorrect, supersededBy, open, openUnjudged, new ArrayList<>(inconsistent));
	}
}
