package com.manish.consistency.service.conflict;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.service.conflict.JudgeReplyParser.UnreadableReplyException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class JudgeReplyParserTest {

	private static final Map<Integer, String> EVIDENCE = Map.of(
			1, "handbook.docx\n¶167\nBusiness travel meal allowance\ndaily maximum\n\n£35 per day\n35 GBP/day\n"
					+ "Meals are reimbursed up to £35 per day.\nhandbook.docx\nAppendix B\nMeal allowance\nrate\n\n"
					+ "£30 per day\n30 GBP/day\nMeal allowance: £30 per day",
			2, "a.docx\n¶1\nExample Ltd\nrevenue\nFY2025\n£12.1m\n12100000 GBP\nRevenue was £12.1m.\nb.docx\n¶2\n"
					+ "Example Ltd\nrevenue\nFY2025\n£12.4m\n12400000 GBP\nRevenue was £12.4m.");

	private final JudgeReplyParser parser = new JudgeReplyParser(JsonMapper.builder().build());

	@Test
	void keepsValidVerdicts() {
		JudgeReplyParser.Result result = parser.parse("""
				{"verdicts":[
				 {"pairId":1,"category":"CONTRADICTION","confidence":0.855,"rationale":"Both set the daily meal allowance, as £35 and £30 per day."},
				 {"pairId":2,"category":"legitimate_update","confidence":0.6,"rationale":"The revenue for FY2025 was revised."}
				]}""", EVIDENCE);

		assertThat(result.returned()).isEqualTo(2);
		assertThat(result.rejected()).isZero();
		assertThat(result.verdicts().get(1)).satisfies(verdict -> {
			assertThat(verdict.category()).isEqualTo(ConflictCategory.CONTRADICTION);
			assertThat(verdict.confidence()).isEqualByComparingTo("0.86");
			assertThat(verdict.rationale()).startsWith("Both set");
		});
		assertThat(result.verdicts().get(2).category()).isEqualTo(ConflictCategory.LEGITIMATE_UPDATE);
	}

	@Test
	void rejectsARationaleWithANumberNotInTheFacts() {
		JudgeReplyParser.Result result = parser.parse("""
				{"verdicts":[{"pairId":1,"category":"CONTRADICTION","confidence":0.9,
				 "rationale":"The allowances differ by £5 per day."}]}""", EVIDENCE);

		assertThat(result.verdicts()).isEmpty();
		assertThat(result.rejected()).isEqualTo(1);
	}

	@Test
	void numbersMustMatchWholeNotAsPartOfALongerNumber() {
		String reply = "{\"verdicts\":[{\"pairId\":2,\"category\":\"LEGITIMATE_UPDATE\",\"confidence\":0.7,"
				+ "\"rationale\":\"%s\"}]}";

		assertThat(parser.parse(reply.formatted("Revenue of £12.1m against £12.4m for FY2025."), EVIDENCE).verdicts())
				.containsOnlyKeys(2);
		// "24" occurs only inside 12400000.
		assertThat(parser.parse(reply.formatted("Revenue rose by 24 in FY2025."), EVIDENCE).verdicts()).isEmpty();
	}

	@Test
	void rejectsUnknownAndRepeatedPairIds() {
		JudgeReplyParser.Result result = parser.parse("""
				{"verdicts":[
				 {"pairId":7,"category":"CONTRADICTION","confidence":0.9,"rationale":"Unknown pair."},
				 {"pairId":2,"category":"CONTRADICTION","confidence":0.9,"rationale":"First answer."},
				 {"pairId":2,"category":"NOT_A_CONFLICT","confidence":0.9,"rationale":"Second answer."},
				 {"pairId":"1","category":"AMBIGUOUS","confidence":0.4,"rationale":"Unclear from the quotes."}
				]}""", EVIDENCE);

		assertThat(result.verdicts()).containsOnlyKeys(1);
		assertThat(result.rejected()).isEqualTo(3);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"pairId\":1,\"category\":\"CONFLICT\",\"confidence\":0.9,\"rationale\":\"x\"}",
			"{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":1.5,\"rationale\":\"x\"}",
			"{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":\"high\",\"rationale\":\"x\"}",
			"{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":-0.1,\"rationale\":\"x\"}",
			"{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":0.9,\"rationale\":\"  \"}",
			"{\"pairId\":1,\"category\":\"CONTRADICTION\",\"confidence\":0.9}",
	})
	void rejectsMalformedVerdicts(String verdict) {
		JudgeReplyParser.Result result = parser.parse("{\"verdicts\":[" + verdict + "]}", EVIDENCE);

		assertThat(result.verdicts()).isEmpty();
		assertThat(result.rejected()).isEqualTo(1);
	}

	@Test
	void acceptsACodeFence() {
		assertThat(parser.parse("```json\n{\"verdicts\":[]}\n```", EVIDENCE).verdicts()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Here is my answer", "[]", "{\"facts\":[]}", "{\"verdicts\":{}}", "" })
	void replyWithoutAVerdictsArrayIsUnreadable(String reply) {
		assertThatThrownBy(() -> parser.parse(reply, EVIDENCE)).isInstanceOf(UnreadableReplyException.class);
	}

	@Test
	void longRationaleIsCut() {
		String rationale = "Both state the meal allowance. ".repeat(30);
		JudgeReplyParser.Result result = parser.parse("{\"verdicts\":[{\"pairId\":1,\"category\":\"CONTRADICTION\","
				+ "\"confidence\":0.9,\"rationale\":\"" + rationale + "\"}]}", EVIDENCE);

		assertThat(result.verdicts().get(1).rationale()).hasSize(JudgeReplyParser.MAX_RATIONALE_LENGTH).endsWith("…");
	}
}
