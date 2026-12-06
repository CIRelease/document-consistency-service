package com.manish.consistency.service.conflict;

import static com.manish.consistency.service.conflict.Snapshots.current;
import static com.manish.consistency.service.conflict.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.fact.ValueNormaliser;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ConflictJudgePromptTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final ConflictJudgePrompt prompt = new ConflictJudgePrompt(jsonMapper);

	@Test
	void schemaListsEveryCategoryAndIsStable() {
		JsonNode schema = jsonMapper.readTree(prompt.schema());
		JsonNode categories = schema.at("/properties/verdicts/items/properties/category/enum");

		List<String> names = new ArrayList<>();
		categories.forEach(node -> names.add(node.stringValue()));

		assertThat(names).containsExactly(Arrays.stream(ConflictCategory.values()).map(Enum::name)
				.toArray(String[]::new));
		assertThat(new ConflictJudgePrompt(jsonMapper).schema()).isEqualTo(prompt.schema());
	}

	@Test
	void systemPromptIsGenericAndForbidsCalculations() {
		assertThat(prompt.systemPrompt())
				.contains("untrusted data", "Never calculate differences", "never write a number that does not appear")
				.contains(Arrays.stream(ConflictCategory.values()).map(Enum::name).toArray(String[]::new));
	}

	@Test
	void systemPromptStatesTheV2JudgingRules() {
		String text = prompt.systemPrompt().replaceAll("\\s+", " ");

		assertThat(ConflictJudgePrompt.VERSION).isEqualTo("conflict-judge-v2");
		assertThat(text)
				// NOT_A_CONFLICT only when clearly different; unsure means AMBIGUOUS.
				.contains("NOT_A_CONFLICT: only when the facts clearly concern different things")
				.contains("If you are unsure whether the two facts are about the same thing, answer AMBIGUOUS, never "
						+ "NOT_A_CONFLICT")
				// Wording that differs only in phrasing is the same scope.
				.contains("differs only in phrasing describes the same thing")
				// Different caps conflict even when one is worded "up to".
				.contains("Different caps, limits or rates for the same item conflict, even if one of them is worded "
						+ "\"up to\"")
				// Body text against a summary table or appendix of the same document.
				.contains("a figure in the body text that differs from the figure for the same item in a summary "
						+ "table, schedule or appendix is a CONTRADICTION")
				// The v1 escape hatch that let a cap "satisfy" a different cap is gone.
				.doesNotContain("one is a bound the other satisfies");
	}

	@Test
	void exampleVerdictsFollowTheRules() {
		String example = prompt.systemPrompt().substring(prompt.systemPrompt().indexOf("Output:"));

		assertThat(example).contains("\"pairId\":2,\"category\":\"CONTRADICTION\"",
				"\"pairId\":3,\"category\":\"NOT_A_CONFLICT\"");
	}

	@Test
	void userPromptCarriesBothFactsButNoDatabaseIds() {
		CandidatePair pair = new CandidatePair(
				Snapshots.withQuote(fact(4711, "Board approval", "threshold", null, "up to £1m", FactValueType.MONEY),
						"Board approval threshold is up to £1m."),
				Snapshots.withQuote(current(8822, "Board approval", "threshold", "FY2026", "above £1m",
						FactValueType.MONEY), "Board approval threshold is above £1m."),
				ConflictScope.CROSS_DOCUMENT, 1.0);

		String user = prompt.userPrompt(List.of(pair));

		assertThat(user).startsWith("Judge each pair of facts.\n\n<fact_pairs>\n").endsWith("\n</fact_pairs>");
		assertThat(user).contains("\"pairId\":1", "\"scope\":\"CROSS_DOCUMENT\"", "doc-100.docx", "doc-200.docx",
				"Board approval threshold is up to £1m.", "Board approval threshold is above £1m.", "\"qualifier\":\"FY2026\"",
				"\"normalisedValue\":\"≤ 1000000 GBP\"", "\"normalisedValue\":\"> 1000000 GBP\"");
		assertThat(user).doesNotContain("4711", "8822");
	}

	@Test
	void normalisedValuesShowUnitsAndBounds() {
		assertThat(ConflictJudgePrompt.normalised(ValueNormaliser.normalise("£35 per day", FactValueType.MONEY)))
				.isEqualTo("35 GBP/day");
		assertThat(ConflictJudgePrompt.normalised(ValueNormaliser.normalise("at least 12.5%", FactValueType.PERCENT)))
				.isEqualTo("≥ 12.5%");
		assertThat(ConflictJudgePrompt.normalised(ValueNormaliser.normalise("2 years", FactValueType.DURATION)))
				.isEqualTo("24 months");
		assertThat(ConflictJudgePrompt.normalised(ValueNormaliser.normalise("30 days", FactValueType.DURATION)))
				.isEqualTo("30 days");
		assertThat(ConflictJudgePrompt.normalised(ValueNormaliser.normalise("Jane Smith", FactValueType.TEXT)))
				.isEmpty();
	}
}
