package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.fact.FactReplyParser.DropReason;
import com.manish.consistency.service.fact.FactReplyParser.UnreadableReplyException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class FactReplyParserTest {

	private static final Map<Long, String> CHUNKS = Map.of(
			11L, "Example Ltd reported revenue of £12.1m for FY2025.\nIts European arm earned €14.2m.",
			12L, "The notice period is 30 days. Expenses are reviewed “annually” by Finance.");

	private final FactReplyParser parser = new FactReplyParser(JsonMapper.builder().build());

	@Test
	void keepsValidFactsWithTheChunksOwnQuoteAndNormalisedValue() {
		FactReplyParser.Result result = parser.parse(reply(
				fact(11, "FINANCIAL", "Example Ltd", "Revenue", "FY2025", "£12.1m", "MONEY",
						"Example Ltd reported revenue of £12.1m for FY2025. Its European"),
				fact(12, "POLICY_RULE", "Finance", "expense review frequency", "", "annually", "DURATION",
						"Expenses are reviewed \\\"annually\\\" by Finance.")), CHUNKS);

		assertThat(result.returned()).isEqualTo(2);
		assertThat(result.droppedTotal()).isZero();
		assertThat(result.facts()).hasSize(2);
		ExtractedFact revenue = result.facts().get(0);
		assertThat(revenue.chunkId()).isEqualTo(11);
		assertThat(revenue.category()).isEqualTo(FactCategory.FINANCIAL);
		assertThat(revenue.attributeKey()).isEqualTo("revenue");
		assertThat(revenue.qualifier()).isEqualTo("FY2025");
		assertThat(revenue.value().type()).isEqualTo(FactValueType.MONEY);
		assertThat(revenue.value().number()).isEqualByComparingTo("12100000");
		assertThat(revenue.value().unit()).isEqualTo("GBP");
		assertThat(revenue.source()).isEqualTo(FactSource.LLM);
		assertThat(revenue.quote()).as("the stored quote is the chunk's own text, line break included")
				.isEqualTo("Example Ltd reported revenue of £12.1m for FY2025.\nIts European");
		ExtractedFact review = result.facts().get(1);
		assertThat(review.qualifier()).as("blank qualifier").isNull();
		assertThat(review.quote()).isEqualTo("Expenses are reviewed “annually” by Finance.");
		assertThat(review.value().durationMonths()).isEqualByComparingTo("12");
	}

	@Test
	void rateBasisInTheQualifierMovesIntoTheValue() {
		Map<Long, String> chunks = Map.of(1L, "Business meals are reimbursed up to £35 per day.");

		FactReplyParser.Result result = parser.parse(reply(
				fact(1, "POLICY_RULE", "Company", "meal allowance", "per day", "£35", "MONEY",
						"reimbursed up to £35 per day")), chunks);

		assertThat(result.facts()).singleElement().satisfies(fact -> {
			assertThat(fact.value().unit()).isEqualTo("GBP/day");
			assertThat(fact.value().text()).isEqualTo("£35");
			assertThat(fact.qualifier()).as("the qualifier held only the basis").isNull();
		});
	}

	@Test
	void rateBasisAfterTheValueInTheQuoteIsAdoptedAndTheQualifierKept() {
		Map<Long, String> chunks = Map.of(1L, "In FY2026 mileage is paid at 45p per mile.");

		FactReplyParser.Result result = parser.parse(reply(
				fact(1, "POLICY_RULE", "mileage", "rate", "FY2026", "45p", "MONEY",
						"In FY2026 mileage is paid at 45p per mile.")), chunks);

		assertThat(result.facts()).singleElement().satisfies(fact -> {
			assertThat(fact.value().unit()).isEqualTo("GBP/mile");
			assertThat(fact.value().number()).isEqualByComparingTo("0.45");
			assertThat(fact.qualifier()).isEqualTo("FY2026");
		});
	}

	@Test
	void dropsAFactWhoseChunkIdIsNotInTheBatch() {
		FactReplyParser.Result result = parser.parse(reply(
				fact(99, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£12.1m", "MONEY",
						"reported revenue of £12.1m")), CHUNKS);

		assertThat(result.facts()).isEmpty();
		assertThat(result.dropped()).containsExactly(Map.entry(DropReason.UNKNOWN_CHUNK, 1));
	}

	@Test
	void dropsAFactWhoseQuoteIsInAnotherChunkOrNowhere() {
		FactReplyParser.Result result = parser.parse(reply(
				fact(12, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£12.1m", "MONEY",
						"reported revenue of £12.1m"),
				fact(11, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£12.1m", "MONEY",
						"revenue was about £12.1m")), CHUNKS);

		assertThat(result.facts()).isEmpty();
		assertThat(result.dropped()).containsExactly(Map.entry(DropReason.QUOTE_NOT_FOUND, 2));
	}

	@Test
	void dropsAFactWhoseValueIsNotInItsQuote() {
		FactReplyParser.Result result = parser.parse(reply(
				fact(11, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£13.1m", "MONEY",
						"reported revenue of £12.1m for FY2025")), CHUNKS);

		assertThat(result.facts()).isEmpty();
		assertThat(result.dropped()).containsExactly(Map.entry(DropReason.VALUE_NOT_IN_QUOTE, 1));
	}

	@Test
	void unknownEnumsAreCoercedAndUnparseableValuesKeptAsText() {
		FactReplyParser.Result result = parser.parse(reply(
				fact(12, "SOMETHING_ELSE", "Example Ltd", "notice period", "", "30 days", "INTERVAL",
						"The notice period is 30 days."),
				fact(11, "financial", "Example Ltd", "revenue", "FY2025", "£12.1m for FY2025", "MONEY",
						"revenue of £12.1m for FY2025")), CHUNKS);

		assertThat(result.coerced()).isEqualTo(1);
		assertThat(result.facts()).hasSize(2);
		assertThat(result.facts().get(0).category()).isEqualTo(FactCategory.OTHER);
		assertThat(result.facts().get(0).value().type()).isEqualTo(FactValueType.TEXT);
		assertThat(result.facts().get(1).category()).as("case-insensitive").isEqualTo(FactCategory.FINANCIAL);
		assertThat(result.facts().get(1).value().type()).as("extra words: kept as text").isEqualTo(FactValueType.TEXT);
	}

	@Test
	void dropsMalformedFactsAndDuplicates() {
		String valid = fact(11, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£12.1m", "MONEY",
				"revenue of £12.1m");
		FactReplyParser.Result result = parser.parse("{\"facts\":[" + valid + "," + valid + ","
				+ "{\"chunkId\":11,\"category\":\"FINANCIAL\"},"
				+ "{\"chunkId\":\"x\",\"category\":\"FINANCIAL\",\"entity\":\"\",\"attribute\":\"a\",\"qualifier\":\"\","
				+ "\"valueText\":\"1\",\"valueType\":\"NUMBER\",\"quote\":\"q\"},"
				+ "{\"chunkId\":11,\"category\":\"FINANCIAL\",\"entity\":\"\",\"attribute\":\"!!!\","
				+ "\"qualifier\":\"\",\"valueText\":\"£12.1m\",\"valueType\":\"MONEY\",\"quote\":\"revenue of £12.1m\"},"
				+ "42]}", CHUNKS);

		assertThat(result.returned()).isEqualTo(6);
		assertThat(result.facts()).hasSize(1);
		assertThat(result.dropped()).containsOnly(Map.entry(DropReason.DUPLICATE, 1),
				Map.entry(DropReason.MALFORMED, 4));
	}

	@Test
	void acceptsChunkIdsWrittenAsStringsAndASurroundingCodeFence() {
		String json = reply(fact(11, "FINANCIAL", "Example Ltd", "revenue", "FY2025", "£12.1m", "MONEY",
				"revenue of £12.1m")).replace("\"chunkId\":11", "\"chunkId\":\"11\"");

		FactReplyParser.Result result = parser.parse("```json\n" + json + "\n```", CHUNKS);

		assertThat(result.facts()).singleElement().satisfies(fact -> assertThat(fact.chunkId()).isEqualTo(11));
	}

	@Test
	void emptyFactListIsFine() {
		assertThat(parser.parse("{\"facts\":[]}", CHUNKS).facts()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "Sorry, I cannot help with that.", "{\"facts\":", "[]", "{\"items\":[]}",
			"{\"facts\":{}}", "null" })
	void unreadableRepliesAreRejectedAsAWhole(String reply) {
		assertThatThrownBy(() -> parser.parse(reply, CHUNKS)).isInstanceOf(UnreadableReplyException.class);
	}

	private static String reply(String... facts) {
		return "{\"facts\":[" + String.join(",", facts) + "]}";
	}

	private static String fact(long chunkId, String category, String entity, String attribute, String qualifier,
			String valueText, String valueType, String quote) {
		return "{\"chunkId\":" + chunkId + ",\"category\":\"" + category + "\",\"entity\":\"" + entity
				+ "\",\"attribute\":\"" + attribute + "\",\"qualifier\":\"" + qualifier + "\",\"valueText\":\""
				+ valueText + "\",\"valueType\":\"" + valueType + "\",\"quote\":\"" + quote + "\"}";
	}
}
