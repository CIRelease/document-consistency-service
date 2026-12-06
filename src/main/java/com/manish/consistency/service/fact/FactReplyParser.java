package com.manish.consistency.service.fact;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.model.fact.Fact;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.model.fact.FactValueType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks an LLM fact-extraction reply in code. The model only proposes; a fact is kept only if
 * <ul>
 * <li>its chunk id belongs to the batch it was asked about,</li>
 * <li>its quote occurs in that chunk's stored text (see {@link QuoteMatcher}), and</li>
 * <li>every digit sequence of its value occurs in the quote, so a real quote cannot carry an invented figure.</li>
 * </ul>
 * Values are then normalised by {@link ValueNormaliser}. Invalid facts are dropped and counted by reason; a reply
 * that is not a JSON object with a {@code facts} array is unreadable as a whole. Pure logic.
 */
public class FactReplyParser {

	/** Longest quote kept; longer ones are not a precise location. */
	static final int MAX_QUOTE_LENGTH = 2000;

	private static final Pattern CODE_FENCE = Pattern.compile("^```[a-zA-Z]*\\s*\\n?(.*?)\\n?```$", Pattern.DOTALL);
	private static final Pattern DIGITS = Pattern.compile("\\d+");

	/** Why a proposed fact was not kept. */
	public enum DropReason {
		/** A required field is missing, blank or of the wrong JSON type. */
		MALFORMED,
		/** The chunk id is not one of the batch's chunks. */
		UNKNOWN_CHUNK,
		/** The quote does not occur in the chunk's text. */
		QUOTE_NOT_FOUND,
		/** A number in the value does not occur in the quote. */
		VALUE_NOT_IN_QUOTE,
		/** The value or quote is too long to be a precise statement. */
		TOO_LONG,
		/** The same fact was already proposed. */
		DUPLICATE
	}

	/**
	 * @param facts    the facts kept, in reply order
	 * @param returned facts the model proposed
	 * @param dropped  facts not kept, by reason
	 * @param coerced  facts kept with an unknown category (as OTHER) or value type (as TEXT)
	 */
	public record Result(List<ExtractedFact> facts, int returned, Map<DropReason, Integer> dropped, int coerced) {

		public Result {
			facts = List.copyOf(facts);
			dropped = Map.copyOf(dropped);
		}

		public int droppedTotal() {
			return dropped.values().stream().mapToInt(Integer::intValue).sum();
		}
	}

	/** Thrown when the reply as a whole cannot be read, so the caller can evict it from the cache and retry. */
	static class UnreadableReplyException extends RuntimeException {

		UnreadableReplyException(String reason) {
			super(reason);
		}
	}

	private final JsonMapper jsonMapper;

	public FactReplyParser(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	/**
	 * @param reply      the model's reply text
	 * @param chunkTexts stored text of each chunk in the batch, by chunk id
	 * @throws UnreadableReplyException if the reply is not a JSON object with a {@code facts} array
	 */
	public Result parse(String reply, Map<Long, String> chunkTexts) {
		JsonNode facts = readFacts(reply);
		List<ExtractedFact> kept = new ArrayList<>();
		Map<DropReason, Integer> dropped = new EnumMap<>(DropReason.class);
		Set<String> seen = new HashSet<>();
		int coerced = 0;
		for (JsonNode item : facts) {
			Proposal proposal = Proposal.of(item);
			if (proposal == null) {
				count(dropped, DropReason.MALFORMED);
				continue;
			}
			String chunkText = chunkTexts.get(proposal.chunkId());
			if (chunkText == null) {
				count(dropped, DropReason.UNKNOWN_CHUNK);
				continue;
			}
			if (proposal.valueText().length() > Fact.MAX_VALUE_TEXT_LENGTH
					|| proposal.quote().length() > MAX_QUOTE_LENGTH) {
				count(dropped, DropReason.TOO_LONG);
				continue;
			}
			String quote = QuoteMatcher.find(chunkText, proposal.quote()).orElse(null);
			if (quote == null) {
				count(dropped, DropReason.QUOTE_NOT_FOUND);
				continue;
			}
			if (!valueInQuote(proposal.valueText(), quote)) {
				count(dropped, DropReason.VALUE_NOT_IN_QUOTE);
				continue;
			}
			FactCategory category = enumValue(FactCategory.class, proposal.category());
			FactValueType valueType = enumValue(FactValueType.class, proposal.valueType());
			if (category == null || valueType == null) {
				coerced++;
			}
			String attribute = truncate(proposal.attribute());
			String attributeKey = AttributeKeys.of(attribute);
			if (attributeKey.isEmpty()) {
				count(dropped, DropReason.MALFORMED);
				continue;
			}
			String qualifier = proposal.qualifier().isBlank() ? null : truncate(proposal.qualifier());
			FactValue value = ValueNormaliser.normalise(proposal.valueText(),
					valueType == null ? FactValueType.TEXT : valueType);
			// "£35" with the qualifier "per day", or with "per day" after it in the quote, is a rate of 35 GBP/day.
			// A qualifier that only held the basis is then empty: it was not a period or condition.
			ValueNormaliser.RecoveredBasis recovered = ValueNormaliser.recoverRateBasis(value, qualifier, quote)
					.orElse(null);
			if (recovered != null) {
				value = recovered.value();
				if (recovered.fromQualifier()) {
					qualifier = null;
				}
			}
			if (!seen.add(proposal.chunkId() + "|" + attributeKey + "|" + qualifier + "|" + value.text() + "|"
					+ quote)) {
				count(dropped, DropReason.DUPLICATE);
				continue;
			}
			kept.add(new ExtractedFact(proposal.chunkId(), category == null ? FactCategory.OTHER : category,
					truncate(proposal.entity()), attribute, attributeKey, qualifier, value, quote, FactSource.LLM));
		}
		return new Result(kept, facts.size(), dropped, coerced);
	}

	private JsonNode readFacts(String reply) {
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
		JsonNode facts = root.get("facts");
		if (facts == null || !facts.isArray()) {
			throw new UnreadableReplyException("no facts array");
		}
		return facts;
	}

	/** Every digit sequence of the value occurs in the quote (compared in folded form). */
	private static boolean valueInQuote(String valueText, String quote) {
		String foldedQuote = QuoteMatcher.fold(quote);
		Matcher digits = DIGITS.matcher(valueText);
		while (digits.find()) {
			if (!foldedQuote.contains(digits.group())) {
				return false;
			}
		}
		return true;
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, String name) {
		try {
			return Enum.valueOf(type, name.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private static String truncate(String value) {
		String text = value.strip().replaceAll("\\s+", " ");
		return text.length() <= Fact.MAX_LABEL_LENGTH ? text : text.substring(0, Fact.MAX_LABEL_LENGTH - 1) + "…";
	}

	private static void count(Map<DropReason, Integer> dropped, DropReason reason) {
		dropped.merge(reason, 1, Integer::sum);
	}

	/** One proposed fact with the right JSON types, or {@code null}. */
	private record Proposal(long chunkId, String category, String entity, String attribute, String qualifier,
			String valueText, String valueType, String quote) {

		static Proposal of(JsonNode item) {
			if (item == null || !item.isObject()) {
				return null;
			}
			Long chunkId = chunkId(item.get("chunkId"));
			String category = string(item, "category", true);
			String entity = string(item, "entity", false);
			String attribute = string(item, "attribute", true);
			String qualifier = string(item, "qualifier", false);
			String valueText = string(item, "valueText", true);
			String valueType = string(item, "valueType", true);
			String quote = string(item, "quote", true);
			if (chunkId == null || category == null || entity == null || attribute == null || qualifier == null
					|| valueText == null || valueType == null || quote == null) {
				return null;
			}
			return new Proposal(chunkId, category, entity, attribute, qualifier, valueText.strip(), valueType,
					quote);
		}

		/** A number, or a string of digits (models sometimes quote ids). */
		private static Long chunkId(JsonNode node) {
			if (node == null) {
				return null;
			}
			if (node.isIntegralNumber() && node.canConvertToLong()) {
				return node.longValue();
			}
			if (node.isString() && node.stringValue().strip().matches("\\d{1,18}")) {
				return Long.parseLong(node.stringValue().strip());
			}
			return null;
		}

		/**
		 * The string field; a missing or null optional field is "". A required field must be a non-blank string.
		 */
		private static String string(JsonNode item, String name, boolean required) {
			JsonNode node = item.get(name);
			if (node == null || node.isNull()) {
				return required ? null : "";
			}
			if (!node.isString()) {
				return null;
			}
			String value = node.stringValue();
			return required && value.isBlank() ? null : value;
		}
	}
}
