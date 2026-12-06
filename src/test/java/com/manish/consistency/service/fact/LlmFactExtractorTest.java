package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Stream;

import com.manish.consistency.client.CachingLlmClient;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.client.FakeLlmClient.ScriptedFact;
import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.client.LlmResponse;
import com.manish.consistency.client.PersonalDataMaskingLlmClient;
import com.manish.consistency.config.AppProperties;
import com.manish.consistency.exception.FactExtractionException;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmTruncatedException;
import com.manish.consistency.model.document.LocationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batching, checking, the evict-and-retry path (through the real masking and cache decorators over a scripted
 * model) and splitting a batch whose reply is truncated. No network.
 */
class LlmFactExtractorTest {

	private static final String VALID = "{\"facts\":[{\"chunkId\":1,\"category\":\"FINANCIAL\",\"entity\":\"Example Ltd\","
			+ "\"attribute\":\"revenue\",\"qualifier\":\"FY2025\",\"valueText\":\"£12.1m\",\"valueType\":\"MONEY\","
			+ "\"quote\":\"Revenue was £12.1m in FY2025.\"}]}";
	private static final String NOT_JSON = "Here are the facts: revenue £12.1m";

	@TempDir
	Path cacheDirectory;

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final Deque<String> script = new ArrayDeque<>();
	private int modelCalls;

	/** Answers from the script in order, like a model whose reply changes between calls. */
	private final LlmClient scriptedModel = request -> {
		modelCalls++;
		return new LlmResponse(script.removeFirst(), 500, 100, request.model(), false);
	};

	private final List<LlmChunk> chunks = List.of(
			new LlmChunk(1, LocationType.PARAGRAPH, "Results · ¶1",
					"Revenue was £12.1m in FY2025. Contact finance@example.com."),
			new LlmChunk(2, LocationType.SHEET_CELL, "Data!A2:B2", "Metric: Staff | FY2025: 262"));

	@Test
	void unreadableReplyIsEvictedFromTheCacheAndRetriedOnce() throws IOException {
		script.add(NOT_JSON);
		script.add(VALID);
		LlmFactExtractor extractor = extractor(cachedChain(), true);

		LlmFactExtractor.Result result = extractor.extract(7, chunks);

		assertThat(modelCalls).isEqualTo(2);
		assertThat(result.facts()).singleElement().satisfies(found -> {
			assertThat(found.fact().chunkId()).isEqualTo(1);
			assertThat(found.fact().value().number()).isEqualByComparingTo("12100000");
			assertThat(found.model()).isEqualTo("test-model");
		});
		assertThat(result.batches()).as("the spreadsheet chunk is not sent").isEqualTo(1);
		assertThat(cacheFiles()).singleElement().satisfies(file ->
				assertThat(Files.readString(file)).contains("Revenue was £12.1m").doesNotContain("Here are the facts"));

		// The cached answer is now the valid one: a second run makes no model call.
		LlmFactExtractor.Result again = extractor.extract(7, chunks);
		assertThat(modelCalls).isEqualTo(2);
		assertThat(again.cacheHits()).isEqualTo(1);
		assertThat(again.facts()).hasSize(1);
	}

	@Test
	void chunkTagsAreBatchLocalAndMappedBackToChunkIds() {
		List<LlmChunk> stored = List.of(
				new LlmChunk(41, LocationType.PARAGRAPH, "Intro · ¶1", "This handbook applies to all staff."),
				new LlmChunk(42, LocationType.PARAGRAPH, "Results · ¶2", "Revenue was £12.1m in FY2025."));
		script.add(VALID.replace("\"chunkId\":1", "\"chunkId\":2"));
		List<String> prompts = new ArrayList<>();
		LlmClient recording = request -> {
			prompts.add(request.userPrompt());
			return scriptedModel.complete(request);
		};

		LlmFactExtractor.Result result = extractor(recording, true).extract(7, stored);

		assertThat(prompts).singleElement().satisfies(prompt -> assertThat(prompt)
				.contains("<chunk id=\"1\" location=\"Intro · ¶1\">", "<chunk id=\"2\" location=\"Results · ¶2\">")
				.doesNotContain("41", "42"));
		assertThat(result.facts()).singleElement()
				.satisfies(found -> assertThat(found.fact().chunkId()).isEqualTo(42));
	}

	@Test
	void replyThatStaysUnreadableFailsExtractionAndIsNotLeftInTheCache() throws IOException {
		script.add(NOT_JSON);
		script.add("{\"facts\":");
		LlmFactExtractor extractor = extractor(cachedChain(), true);

		assertThatThrownBy(() -> extractor.extract(7, chunks))
				.isInstanceOf(FactExtractionException.class)
				.hasMessage(LlmFactExtractor.UNREADABLE);
		assertThat(modelCalls).isEqualTo(2);
		assertThat(cacheFiles()).isEmpty();
	}

	@Test
	void truncatedReplyForALargeBatchSucceedsAfterSplitting() {
		List<LlmChunk> stored = new ArrayList<>();
		List<ScriptedFact> scripted = new ArrayList<>();
		for (int i = 1; i <= 5; i++) {
			String sentence = "Site " + (char) ('A' + i - 1) + " headcount was " + (100 + i) + " in FY2025.";
			stored.add(new LlmChunk(10 + i, LocationType.PARAGRAPH, "¶" + i, sentence));
			scripted.add(new ScriptedFact(sentence, "Site " + (char) ('A' + i - 1), "headcount",
					String.valueOf(100 + i), "NUMBER"));
		}
		FakeLlmClient model = new FakeLlmClient();
		// Too many facts for the output cap whenever more than two chunks are sent together.
		model.respondWith(request -> {
			if (FakeLlmClient.chunkIds(request).size() > 2) {
				throw new LlmTruncatedException(8192);
			}
			return FakeLlmClient.facts(request, scripted);
		});

		LlmFactExtractor.Result result = extractor(model, true).extract(7, stored);

		// 5 chunks → 2 + 3; the 3 → 1 + 2. Every request tags its own chunks from 1.
		assertThat(model.requests()).extracting(FakeLlmClient::chunkIds).containsExactly(
				List.of(1L, 2L, 3L, 4L, 5L), List.of(1L, 2L), List.of(1L, 2L, 3L), List.of(1L), List.of(1L, 2L));
		assertThat(result.facts()).extracting(found -> found.fact().chunkId())
				.containsExactly(11L, 12L, 13L, 14L, 15L);
		assertThat(result.facts()).extracting(found -> found.fact().value().number().intValue())
				.containsExactly(101, 102, 103, 104, 105);
		assertThat(result.batches()).isEqualTo(1);
		assertThat(result.splits()).isEqualTo(2);
		assertThat(model.evictions()).as("a truncated reply is never cached").isEmpty();
	}

	@Test
	void singleChunkWhoseReplyIsStillTruncatedFailsClearly() {
		List<LlmChunk> stored = List.of(
				new LlmChunk(21, LocationType.PARAGRAPH, "¶1", "This handbook applies to all staff."),
				new LlmChunk(22, LocationType.PARAGRAPH, "¶2", "Revenue was £12.1m in FY2025."));
		FakeLlmClient model = new FakeLlmClient();
		// The second chunk alone still produces more output than the cap allows.
		model.respondWith(request -> {
			if (request.userPrompt().contains("Revenue was £12.1m")) {
				throw new LlmTruncatedException(8192);
			}
			return FakeLlmClient.NO_FACTS;
		});

		assertThatThrownBy(() -> extractor(model, true).extract(7, stored))
				.isInstanceOf(FactExtractionException.class)
				.hasMessage("The LLM reply was truncated at 8192 output tokens for a single chunk, so the batch "
						+ "cannot be split further.");
		assertThat(model.requests()).extracting(FakeLlmClient::chunkIds)
				.containsExactly(List.of(1L, 2L), List.of(1L), List.of(1L));
	}

	@Test
	void otherFailedCallsAreNotRetriedBySplitting() {
		FakeLlmClient model = new FakeLlmClient();
		model.respondWith(request -> {
			throw new LlmCallException("LLM call failed with HTTP status 529");
		});

		assertThatThrownBy(() -> extractor(model, true).extract(7, List.of(
				new LlmChunk(31, LocationType.PARAGRAPH, "¶1", "First paragraph of text."),
				new LlmChunk(32, LocationType.PARAGRAPH, "¶2", "Second paragraph of text."))))
				.isExactlyInstanceOf(LlmCallException.class);
		assertThat(model.requests()).hasSize(1);
	}

	@Test
	void halvesAreTaggedFromOneAndKeepTheirChunkIds() {
		LlmBatch batch = new LlmBatch(List.of(new LlmBatch.Entry(41, "¶1", "One."), new LlmBatch.Entry(42, "¶2", "Two."),
				new LlmBatch.Entry(43, "¶3", "Three.")));

		List<LlmBatch> halves = batch.halves();

		assertThat(halves).extracting(LlmBatch::chunkIds).containsExactly(List.of(41L), List.of(42L, 43L));
		assertThat(halves.get(1).text()).isEqualTo("<chunk id=\"1\" location=\"¶2\">\nTwo.\n</chunk>\n"
				+ "<chunk id=\"2\" location=\"¶3\">\nThree.\n</chunk>");
		assertThat(halves.get(1).chunkId(2)).isEqualTo(43);
		assertThat(batch.toString()).doesNotContain("One.");
		assertThatThrownBy(() -> halves.get(0).halves()).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void requestCarriesTheSchemaOnlyWhenStructuredOutputIsOn() {
		LlmBatch batch = new LlmBatch(List.of(new LlmBatch.Entry(1, "x", "Text.")));

		LlmRequest structured = extractor(scriptedModel, true).request(batch);
		LlmRequest plain = extractor(scriptedModel, false).request(batch);

		assertThat(structured.outputSchema()).isEqualTo(new FactExtractionPrompt(jsonMapper).schema());
		assertThat(structured.maxTokens()).isEqualTo(8192);
		assertThat(structured.promptVersion()).isEqualTo(FactExtractionPrompt.VERSION);
		assertThat(structured.userPrompt()).contains("<chunk id=\"1\" location=\"x\">");
		assertThat(plain.hasOutputSchema()).isFalse();
	}

	@Test
	void cachedRepliesToAnEarlierPromptAreNotReused() throws IOException {
		LlmBatch batch = new LlmBatch(List.of(new LlmBatch.Entry(1, "¶1", "Revenue was £12.1m in FY2025.")));
		LlmRequest request = extractor(scriptedModel, true).request(batch);
		assertThat(request.promptVersion()).isEqualTo(FactExtractionPrompt.VERSION).isEqualTo("fact-extraction-v3");
		assertThat(request.systemPrompt()).isEqualTo(new FactExtractionPrompt(jsonMapper).systemPrompt());
		// Replies cached for the same batch under an earlier version and an earlier wording of the prompt.
		LlmClient cache = cachedChain();
		script.add(VALID);
		script.add(VALID);
		cache.complete(new LlmRequest(request.model(), request.systemPrompt(), request.userPrompt(),
				request.maxTokens(), "fact-extraction-v2", request.effort(), request.outputSchema()));
		cache.complete(new LlmRequest(request.model(), "An earlier system prompt.", request.userPrompt(),
				request.maxTokens(), request.promptVersion(), request.effort(), request.outputSchema()));
		assertThat(modelCalls).isEqualTo(2);

		script.add(VALID);
		assertThat(cache.complete(request).cacheHit()).isFalse();
		assertThat(modelCalls).as("the current prompt misses both cached replies").isEqualTo(3);
		assertThat(cacheFiles()).hasSize(3);
	}

	@Test
	void documentWithOnlySpreadsheetChunksMakesNoCall() {
		LlmFactExtractor.Result result = extractor(scriptedModel, true).extract(7, List.of(chunks.get(1)));

		assertThat(result.batches()).isZero();
		assertThat(result.facts()).isEmpty();
		assertThat(modelCalls).isZero();
	}

	private LlmClient cachedChain() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC);
		return new PersonalDataMaskingLlmClient(new CachingLlmClient(scriptedModel, cacheDirectory, jsonMapper, clock));
	}

	private LlmFactExtractor extractor(LlmClient client, boolean structuredOutput) {
		AppProperties.Llm settings = new AppProperties.Llm("unused", "test-model", "test-model", null, null,
				Duration.ofSeconds(1), 0, "low", 12000, 8192, structuredOutput, new AppProperties.Pricing(null, null));
		return new LlmFactExtractor(client, new FactExtractionPrompt(jsonMapper), new FactReplyParser(jsonMapper),
				settings);
	}

	private List<Path> cacheFiles() throws IOException {
		if (!Files.isDirectory(cacheDirectory)) {
			return List.of();
		}
		try (Stream<Path> files = Files.list(cacheDirectory)) {
			return files.filter(file -> file.toString().endsWith(".json")).toList();
		}
	}
}
