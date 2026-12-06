package com.manish.consistency.service.conflict;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.model.conflict.ConflictCategory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a conflict-judge reply in code. A verdict is kept only if
 * <ul>
 * <li>its pairId is one of the batch's pairs and is not repeated,</li>
 * <li>its category is a known value and its confidence is a number from 0 to 1,</li>
 * <li>its rationale is not blank, and</li>
 * <li>every digit sequence in the rationale is a whole digit sequence of the two facts shown to the judge, so the
 * rationale cannot carry an invented figure or a calculation.</li>
 * </ul>
 * A reply that is not a JSON object with a {@code verdicts} array is unreadable as a whole. Pure logic.
 */
public class JudgeReplyParser {

	/** Longest rationale kept; longer ones are cut. */
	static final int MAX_RATIONALE_LENGTH = 500;

	private static final Pattern CODE_FENCE = Pattern.compile("^```[a-zA-Z]*\\s*\\n?(.*?)\\n?```$", Pattern.DOTALL);
	private static final Pattern DIGITS = Pattern.compile("\\d+");

	/** A checked verdict. */
	public record Verdict(ConflictCategory category, BigDecimal confidence, String rationale) {
	}

	/**
	 * @param verdicts the kept verdicts, by pairId
	 * @param returned verdicts the model gave
	 * @param rejected verdicts not kept
	 */
	public record Result(Map<Integer, Verdict> verdicts, int returned, int rejected) {

		public Result {
			verdicts = Map.copyOf(verdicts);
		}
	}

	/** Thrown when the reply as a whole cannot be read, so the caller can evict it from the cache and retry. */
	static class UnreadableReplyException extends RuntimeException {

		UnreadableReplyException(String reason) {
			super(reason);
		}
	}

	private final JsonMapper jsonMapper;

	public JudgeReplyParser(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	/**
	 * @param reply    the model's reply text
	 * @param evidence for each pairId of the batch, the text of both facts as shown to the judge
	 * @throws UnreadableReplyException if the reply is not a JSON object with a {@code verdicts} array
	 */
	public Result parse(String reply, Map<Integer, String> evidence) {
		JsonNode verdicts = readVerdicts(reply);
		Map<Integer, Verdict> kept = new HashMap<>();
		Set<Integer> seen = new HashSet<>();
		int rejected = 0;
		for (JsonNode item : verdicts) {
			Integer pairId = pairId(item);
			if (pairId == null || !evidence.containsKey(pairId) || !seen.add(pairId)) {
				// A repeated pairId makes both answers for it untrustworthy.
				if (pairId != null && kept.remove(pairId) != null) {
					rejected++;
				}
				rejected++;
				continue;
			}
			Verdict verdict = verdict(item, evidence.get(pairId));
			if (verdict == null) {
				rejected++;
				continue;
			}
			kept.put(pairId, verdict);
		}
		return new Result(kept, verdicts.size(), rejected);
	}

	private JsonNode readVerdicts(String reply) {
		String text = reply == null ? "" : reply.strip();
		Matcher fence = CODE_FENCE.matcher(text);
		if (fence.matches()) {
			text = fence.group(1).strip();
		}
		JsonNode root;
		try {
			root = jsonMapper.readTree(text);
		}
		catch (JacksonException ex) {
			// The parser's message can quote the reply, so only the type is passed on.
			throw new UnreadableReplyException("not JSON (" + ex.getClass().getSimpleName() + ")");
		}
		if (root == null || !root.isObject()) {
			throw new UnreadableReplyException("not a JSON object");
		}
		JsonNode verdicts = root.get("verdicts");
		if (verdicts == null || !verdicts.isArray()) {
			throw new UnreadableReplyException("no verdicts array");
		}
		return verdicts;
	}

	private static Integer pairId(JsonNode item) {
		if (item == null || !item.isObject()) {
			return null;
		}
		JsonNode node = item.get("pairId");
		if (node != null && node.isIntegralNumber() && node.canConvertToInt()) {
			return node.intValue();
		}
		if (node != null && node.isString() && node.stringValue().strip().matches("\\d{1,9}")) {
			return Integer.parseInt(node.stringValue().strip());
		}
		return null;
	}

	private static Verdict verdict(JsonNode item, String evidence) {
		ConflictCategory category = category(item.get("category"));
		BigDecimal confidence = confidence(item.get("confidence"));
		JsonNode rationaleNode = item.get("rationale");
		if (category == null || confidence == null || rationaleNode == null || !rationaleNode.isString()) {
			return null;
		}
		String rationale = rationaleNode.stringValue().strip().replaceAll("\\s+", " ");
		if (rationale.isEmpty() || !numbersFromEvidence(rationale, evidence)) {
			return null;
		}
		if (rationale.length() > MAX_RATIONALE_LENGTH) {
			rationale = rationale.substring(0, MAX_RATIONALE_LENGTH - 1) + "…";
		}
		return new Verdict(category, confidence, rationale);
	}

	private static ConflictCategory category(JsonNode node) {
		if (node == null || !node.isString()) {
			return null;
		}
		try {
			return ConflictCategory.valueOf(node.stringValue().strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	/** A number from 0 to 1, rounded to two decimal places (the column's scale). */
	private static BigDecimal confidence(JsonNode node) {
		if (node == null || !node.isNumber()) {
			return null;
		}
		BigDecimal value = node.decimalValue();
		if (value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0) {
			return null;
		}
		return value.setScale(2, RoundingMode.HALF_UP);
	}

	/**
	 * Every digit sequence of the rationale is a whole digit sequence of the facts, so "£5" is not accepted just
	 * because the facts say "£35". Both sides split "1,000" and "12.1" the same way, into "1"/"000" and "12"/"1".
	 */
	private static boolean numbersFromEvidence(String rationale, String evidence) {
		Set<String> allowed = new HashSet<>();
		Matcher inEvidence = DIGITS.matcher(evidence);
		while (inEvidence.find()) {
			allowed.add(inEvidence.group());
		}
		Matcher inRationale = DIGITS.matcher(rationale);
		while (inRationale.find()) {
			if (!allowed.contains(inRationale.group())) {
				return false;
			}
		}
		return true;
	}
}
