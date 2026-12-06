package com.manish.consistency.service.fact;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactValueType;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fact-extraction prompt: a generic system prompt from {@value #SYSTEM_PROMPT_RESOURCE}, the user prompt that
 * wraps one batch of tagged chunks, and the JSON schema of the reply, built from the Java enums so the three can
 * never disagree about categories or value types.
 * <p>
 * The response cache key includes the system prompt, the user prompt and the schema, so editing any of them never
 * reuses an old answer. {@link #VERSION} is recorded on every fact for traceability: bump it when the wording
 * changes.
 */
@Component
public class FactExtractionPrompt {

	public static final String VERSION = "fact-extraction-v3";

	static final String SYSTEM_PROMPT_RESOURCE = "prompts/fact-extraction-system.txt";

	/** The fields of one fact in the reply, in the order the prompt lists them. */
	static final List<String> FACT_FIELDS = List.of("chunkId", "category", "entity", "attribute", "qualifier",
			"valueText", "valueType", "quote");

	private final String systemPrompt;
	private final String schema;

	public FactExtractionPrompt(JsonMapper jsonMapper) {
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

	/** The batch's tagged chunks inside a delimited block. */
	public String userPrompt(LlmBatch batch) {
		return "Extract the facts from these document chunks.\n\n<document_chunks>\n" + batch.text()
				+ "\n</document_chunks>";
	}

	/** Built from ordered maps only, so the serialised schema (part of the cache key) is the same on every run. */
	private static Map<String, Object> schemaTree() {
		Map<String, Object> properties = object(
				"chunkId", object("type", "integer"),
				"category", object("type", "string", "enum", names(FactCategory.values())),
				"entity", object("type", "string"),
				"attribute", object("type", "string"),
				"qualifier", object("type", "string"),
				"valueText", object("type", "string"),
				"valueType", object("type", "string", "enum", names(FactValueType.values())),
				"quote", object("type", "string"));
		Map<String, Object> fact = object("type", "object", "properties", properties, "required", FACT_FIELDS,
				"additionalProperties", false);
		return object("type", "object", "properties", object("facts", object("type", "array", "items", fact)),
				"required", List.of("facts"), "additionalProperties", false);
	}

	/** An insertion-ordered JSON object from alternating names and values. */
	private static Map<String, Object> object(Object... namesAndValues) {
		Map<String, Object> object = new LinkedHashMap<>();
		for (int i = 0; i < namesAndValues.length; i += 2) {
			object.put((String) namesAndValues[i], namesAndValues[i + 1]);
		}
		return object;
	}

	private static List<String> names(Enum<?>[] values) {
		return Arrays.stream(values).map(Enum::name).toList();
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
