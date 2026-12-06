package com.manish.consistency.service.conflict;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.List;

import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.conflict.DetectionMethod;
import com.manish.consistency.service.conflict.ResolutionEffects.Decision;
import org.junit.jupiter.api.Test;

/**
 * What accepting a document does for each resolution. Fact ids 1–9 belong to the document under review, 100+ to
 * the repository.
 */
class ResolutionEffectsTest {

	@Test
	void keepNewSupersedesTheExistingFact() {
		ResolutionEffects.Result result = ResolutionEffects.of(List.of(cross(1, 100, ConflictResolution.KEEP_NEW)));

		assertThat(result.incorrect()).isEmpty();
		assertThat(result.supersededBy()).containsExactly(entry(100L, 1L));
		assertThat(result.consistent()).isTrue();
	}

	@Test
	void keepExistingMakesTheNewFactIncorrect() {
		ResolutionEffects.Result result = ResolutionEffects.of(
				List.of(cross(1, 100, ConflictResolution.KEEP_EXISTING)));

		assertThat(result.incorrect()).containsExactly(1L);
		assertThat(result.supersededBy()).isEmpty();
	}

	@Test
	void keepThisMakesTheOtherFactIncorrect() {
		assertThat(ResolutionEffects.of(List.of(within(1, 2, 2L))).incorrect()).containsExactly(1L);
		assertThat(ResolutionEffects.of(List.of(within(1, 2, 1L))).incorrect()).containsExactly(2L);
	}

	@Test
	void bothValidNotAConflictAndDismissedPairsChangeNothing() {
		ResolutionEffects.Result result = ResolutionEffects.of(List.of(
				cross(1, 100, ConflictResolution.BOTH_VALID),
				cross(2, 101, ConflictResolution.NOT_A_CONFLICT),
				new Decision(3, ConflictScope.WITHIN_DOCUMENT, ConflictStatus.AUTO_DISMISSED,
						DetectionMethod.LLM_JUDGE, null, 3, 4, null)));

		assertThat(result.incorrect()).isEmpty();
		assertThat(result.supersededBy()).isEmpty();
		assertThat(result.open()).isZero();
	}

	@Test
	void openConflictsAreCountedWithTheUnjudgedOnesApart() {
		ResolutionEffects.Result result = ResolutionEffects.of(List.of(
				open(1, DetectionMethod.LLM_JUDGE),
				open(2, DetectionMethod.JUDGE_FAILED),
				open(3, DetectionMethod.NOT_JUDGED_LIMIT),
				cross(4, 100, ConflictResolution.KEEP_NEW)));

		assertThat(result.open()).isEqualTo(3);
		assertThat(result.openUnjudged()).isEqualTo(2);
	}

	@Test
	void aFactBothKeptAndRejectedMakesTheResolutionsInconsistent() {
		// Fact 1 replaces fact 100, but loses to fact 2 inside the document.
		ResolutionEffects.Result result = ResolutionEffects.of(List.of(
				new Decision(10, ConflictScope.CROSS_DOCUMENT, ConflictStatus.RESOLVED, DetectionMethod.LLM_JUDGE,
						ConflictResolution.KEEP_NEW, 1, 100, null),
				new Decision(11, ConflictScope.WITHIN_DOCUMENT, ConflictStatus.RESOLVED, DetectionMethod.LLM_JUDGE,
						ConflictResolution.KEEP_THIS, 1, 2, 2L),
				new Decision(12, ConflictScope.CROSS_DOCUMENT, ConflictStatus.RESOLVED, DetectionMethod.LLM_JUDGE,
						ConflictResolution.BOTH_VALID, 2, 100, null)));

		assertThat(result.consistent()).isFalse();
		assertThat(result.inconsistentConflicts()).containsExactly(10L, 11L);
	}

	@Test
	void anExistingFactReplacedTwiceLinksToTheLowerId() {
		ResolutionEffects.Result result = ResolutionEffects.of(List.of(
				cross(5, 100, ConflictResolution.KEEP_NEW),
				cross(3, 100, ConflictResolution.KEEP_NEW)));

		assertThat(result.supersededBy()).containsEntry(100L, 3L).hasSize(1);
		assertThat(result.consistent()).isTrue();
	}

	private static Decision cross(long factId, long existingId, ConflictResolution resolution) {
		return new Decision(factId * 10, ConflictScope.CROSS_DOCUMENT, ConflictStatus.RESOLVED,
				DetectionMethod.LLM_JUDGE, resolution, factId, existingId, null);
	}

	private static Decision within(long factId, long otherFactId, Long keptFactId) {
		return new Decision(factId * 10, ConflictScope.WITHIN_DOCUMENT, ConflictStatus.RESOLVED,
				DetectionMethod.LLM_JUDGE, ConflictResolution.KEEP_THIS, factId, otherFactId, keptFactId);
	}

	private static Decision open(long id, DetectionMethod method) {
		return new Decision(id, ConflictScope.CROSS_DOCUMENT, ConflictStatus.OPEN, method, null, id, 100 + id, null);
	}
}
