package com.manish.consistency.service.conflict;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.fact.FactValue;
import com.manish.consistency.service.fact.ValueNormaliser;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The conflict-judge prompt: a generic system prompt from {@value #SYSTEM_PROMPT_RESOURCE}, the user prompt that
 * carries one batch of fact pairs as JSON inside a delimited block, and the JSON schema of the reply, built from
 * {@link ConflictCategory} so the prompt, schema and code never disagree.
 * <p>
 * Pairs are numbered 1..n within the batch; database ids are never sent, so the same content gives the same prompt
 * (and a response-cache hit) when a document is uploaded again. {@link #VERSION} is recorded on every judged
 * conflict: bump it when the wording changes.
 */
@Component
public class ConflictJudgePrompt {

	public static final String VERSION = "conflict-judge-v2";

	static final String SYSTEM_PROMPT_RESOURCE = "prompts/conflict-judge-system.txt";

	static final List<String> VERDICT_FIELDS = List.of("pairId", "category", "confidence", "rationale");

	private final JsonMapper jsonMapper;
	private final String systemPrompt;
	private final String schema;

	public ConflictJudgePrompt(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
		this.systemPrompt = load(SYSTEM_PROMPT_RESOURCE);
		this.schema = jsonMapper.writeValueAsString(schemaTree());
	}

	public String systemPrompt() {
		return systemPrompt;
	}

	/** The JSON schema of a reply (structured output). */
	public String schema() {
		return schema;
	}

	/** The batch's pairs, numbered from 1 in the given order, as JSON inside a delimited block. */
	public String userPrompt(List<CandidatePair> pairs) {
		List<Map<String, Object>> items = new ArrayList<>();
		for (int i = 0; i < pairs.size(); i++) {
			CandidatePair pair = pairs.get(i);
			items.add(object("pairId", i + 1, "scope", pair.scope().name(), "factA", fact(pair.fact()),
					"factB", fact(pair.other())));
		}
		return "Judge each pair of facts.\n\n<fact_pairs>\n" + jsonMapper.writeValueAsString(object("pairs", items))
				+ "\n</fact_pairs>";
	}

	/**
	 * Everything the prompt shows about a fact, joined: the judge's rationale may only use numbers found here.
	 */
	static String evidence(FactSnapshot fact) {
		return String.join("\n", fact.documentFilename(), fact.locationLabel(), fact.entity(), fact.attribute(),
				fact.qualifier() == null ? "" : fact.qualifier(), fact.value().text(), normalised(fact.value()),
				fact.quote());
	}

	/**
	 * The normalised value as shown to the judge, with any bound as a symbol: "35 GBP/day", "≤ 1000000 GBP",
	 * "12.5%", "2026-03-31", "24 months", "30 days". Empty for TEXT.
	 */
	static String normalised(FactValue value) {
		String plain = switch (value.type()) {
			case MONEY, NUMBER -> value.number() == null ? ""
					: plain(value.number()) + (value.unit() == null ? "" : " " + value.unit());
			case PERCENT -> value.number() == null ? "" : plain(value.number()) + "%";
			case DATE -> value.date() == null ? "" : value.date().toString();
			case DURATION -> value.durationMonths() != null ? plain(value.durationMonths()) + " months"
					: value.number() == null || value.unit() == null ? ""
							: plain(value.number()) + " " + value.unit().toLowerCase(Locale.ROOT).replace('_', ' ');
			case TEXT -> "";
		};
		if (plain.isEmpty()) {
			return plain;
		}
		return switch (ValueNormaliser.bound(value.text())) {
			case EXACT -> plain;
			case AT_MOST -> "≤ " + plain;
			case LESS_THAN -> "< " + plain;
			case AT_LEAST -> "≥ " + plain;
			case MORE_THAN -> "> " + plain;
		};
	}

	private static Map<String, Object> fact(FactSnapshot fact) {
		return object("document", fact.documentFilename(), "location", fact.locationLabel(), "entity", fact.entity(),
				"attribute", fact.attribute(), "qualifier", fact.qualifier() == null ? "" : fact.qualifier(),
				"valueText", fact.value().text(), "valueType", fact.value().type().name(),
				"normalisedValue", normalised(fact.value()), "quote", fact.quote());
	}

	private static String plain(BigDecimal value) {
		BigDecimal stripped = value.stripTrailingZeros();
		return (stripped.scale() < 0 ? stripped.setScale(0) : stripped).toPlainString();
	}

	/** Built from ordered maps only, so the serialised schema (part of the cache key) is the same on every run. */
	private static Map<String, Object> schemaTree() {
		Map<String, Object> properties = object(
				"pairId", object("type", "integer"),
				"category", object("type", "string", "enum",
						Arrays.stream(ConflictCategory.values()).map(Enum::name).toList()),
				"confidence", object("type", "number"),
				"rationale", object("type", "string"));
		Map<String, Object> verdict = object("type", "object", "properties", properties, "required", VERDICT_FIELDS,
				"additionalProperties", false);
		return object("type", "object", "properties", object("verdicts", object("type", "array", "items", verdict)),
				"required", List.of("verdicts"), "additionalProperties", false);
	}

	/** An insertion-ordered JSON object from alternating names and values. */
	private static Map<String, Object> object(Object... namesAndValues) {
		Map<String, Object> object = new LinkedHashMap<>();
		for (int i = 0; i < namesAndValues.length; i += 2) {
			object.put((String) namesAndValues[i], namesAndValues[i + 1]);
		}
		return object;
	}

	private static String load(String resource) {
		try (InputStream in = new ClassPathResource(resource).getInputStream()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not load prompt resource " + resource, ex);
		}
	}
}
