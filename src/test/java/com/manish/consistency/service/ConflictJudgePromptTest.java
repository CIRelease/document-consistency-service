package com.manish.consistency.service;

import static com.manish.consistency.service.Snapshots.current;
import static com.manish.consistency.service.Snapshots.fact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.manish.consistency.model.ConflictCategory;
import com.manish.consistency.model.ConflictScope;
import com.manish.consistency.model.FactValueType;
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
	void userPromptCarriesBothFactsButNoDatabaseIds() {
		CandidatePair pair = new CandidatePair(
				fact(4711, "Board approval", "threshold", null, "up to £1m", FactValueType.MONEY),
				current(8822, "Board approval", "threshold", "FY2026", "above £1m", FactValueType.MONEY),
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
