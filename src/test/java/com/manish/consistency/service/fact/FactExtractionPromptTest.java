package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import com.manish.consistency.client.PersonalDataMasker;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactValueType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class FactExtractionPromptTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final FactExtractionPrompt prompt = new FactExtractionPrompt(jsonMapper);

	@Test
	void schemaEnumsMatchTheJavaEnums() {
		JsonNode item = jsonMapper.readTree(prompt.schema()).path("properties").path("facts").path("items");

		assertThat(strings(item.path("properties").path("category").path("enum")))
				.containsExactlyElementsOf(Arrays.stream(FactCategory.values()).map(Enum::name).toList());
		assertThat(strings(item.path("properties").path("valueType").path("enum")))
				.containsExactlyElementsOf(Arrays.stream(FactValueType.values()).map(Enum::name).toList());
	}

	@Test
	void schemaRequiresEveryFieldAndNothingElse() {
		JsonNode root = jsonMapper.readTree(prompt.schema());
		JsonNode item = root.path("properties").path("facts").path("items");

		assertThat(strings(root.path("required"))).containsExactly("facts");
		assertThat(root.path("additionalProperties").asBoolean(true)).isFalse();
		assertThat(strings(item.path("required"))).containsExactlyElementsOf(FactExtractionPrompt.FACT_FIELDS);
		assertThat(item.path("properties").propertyNames())
				.containsExactlyElementsOf(FactExtractionPrompt.FACT_FIELDS);
		assertThat(item.path("additionalProperties").asBoolean(true)).isFalse();
		assertThat(item.path("properties").path("chunkId").path("type").asString()).isEqualTo("integer");
	}

	@Test
	void schemaIsTheSameTextEveryTime() {
		assertThat(new FactExtractionPrompt(jsonMapper).schema()).isEqualTo(prompt.schema());
	}

	@Test
	void systemPromptLoadsAndNamesEveryCategoryAndValueType() {
		assertThat(prompt.systemPrompt()).isNotBlank().contains("untrusted data");
		for (FactCategory category : FactCategory.values()) {
			assertThat(prompt.systemPrompt()).contains(category.name());
		}
		for (FactValueType type : FactValueType.values()) {
			assertThat(prompt.systemPrompt()).contains(type.name());
		}
	}

	@Test
	void systemPromptAsksForStandaloneStatementKinds() {
		assertThat(prompt.systemPrompt()).contains(
				"identifiers and reference numbers of organisations, contracts, policies or systems",
				"business addresses of organisations, sites and offices",
				"the date a role, contract or arrangement starts or ends",
				"where data is stored, processed or copied to",
				"which item is ranked highest or lowest",
				"a stated cause of an event",
				"valueType TEXT, except that a single complete date stays DATE");
	}

	@Test
	void systemPromptExcludesPersonalDataAboutIndividuals() {
		assertThat(prompt.systemPrompt()).contains(
				"personal data about individuals: home or personal addresses and personal identification numbers",
				"Extract identifiers and addresses of\n  organisations, sites, contracts, policies and systems only.");
	}

	@Test
	void systemPromptPassesThroughPersonalDataMaskingUnchanged() {
		PersonalDataMasker.Masking masking = PersonalDataMasker.mask(prompt.systemPrompt());

		assertThat(masking.texts()).containsExactly(prompt.systemPrompt());
		assertThat(masking.valueByPlaceholder()).isEmpty();
	}

	@Test
	void userPromptWrapsTheBatchInADelimitedBlock() {
		LlmBatch batch = new LlmBatch(List.of(new LlmBatch.Entry(1, "Page 1", "Text.")));

		assertThat(prompt.userPrompt(batch)).endsWith("<document_chunks>\n<chunk id=\"1\" location=\"Page 1\">\nText.\n"
				+ "</chunk>\n</document_chunks>");
	}

	private static List<String> strings(JsonNode array) {
		return array.values().stream().map(JsonNode::asString).toList();
	}
}
