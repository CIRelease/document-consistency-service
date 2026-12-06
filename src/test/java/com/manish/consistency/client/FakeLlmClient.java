package com.manish.consistency.client;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.service.conflict.ConflictJudgePrompt;

/**
 * A programmable {@link LlmClient} for tests: never touches the network. By default a fact-extraction request gets
 * {@value #NO_FACTS} and a judge request gets {@value #NO_VERDICTS} (so judged pairs end up AMBIGUOUS). Tests set a
 * responder (which may also throw) and reset it afterwards, because integration tests share one application context.
 */
public class FakeLlmClient implements LlmClient {

	public static final String NO_FACTS = "{\"facts\":[]}";
	public static final String NO_VERDICTS = "{\"verdicts\":[]}";
	public static final String MODEL = "fake-model";

	private static final Function<LlmRequest, String> DEFAULT = request -> isJudge(request) ? NO_VERDICTS : NO_FACTS;
	private static final Pattern CHUNK_ID = Pattern.compile("<chunk id=\"(\\d+)\"");
	private static final Pattern PAIR_ID = Pattern.compile("\"pairId\":(\\d+)");
	private static final Pattern CHUNK_TEXT = Pattern.compile("<chunk id=\"(\\d+)\"[^>]*>\\n?(.*?)\\n?</chunk>",
			Pattern.DOTALL);

	private volatile Function<LlmRequest, String> responder = DEFAULT;
	private final List<LlmRequest> requests = new CopyOnWriteArrayList<>();
	private final List<LlmRequest> evictions = new CopyOnWriteArrayList<>();

	@Override
	public LlmResponse complete(LlmRequest request) {
		requests.add(request);
		return new LlmResponse(responder.apply(request), 1000, 200, MODEL, false);
	}

	@Override
	public void evict(LlmRequest request) {
		evictions.add(request);
	}

	public void respondWith(Function<LlmRequest, String> responder) {
		this.responder = responder;
	}

	/** Back to the default reply, with no recorded requests. */
	public void reset() {
		responder = DEFAULT;
		requests.clear();
		evictions.clear();
	}

	public List<LlmRequest> requests() {
		return List.copyOf(requests);
	}

	public List<LlmRequest> evictions() {
		return List.copyOf(evictions);
	}

	/** Whether the request is for the conflict judge (otherwise it is for fact extraction). */
	public static boolean isJudge(LlmRequest request) {
		return ConflictJudgePrompt.VERSION.equals(request.promptVersion());
	}

	/** The pair ids in a judge request's user prompt, in order. */
	public static List<Integer> pairIds(LlmRequest request) {
		Matcher matcher = PAIR_ID.matcher(request.userPrompt());
		List<Integer> ids = new ArrayList<>();
		while (matcher.find()) {
			ids.add(Integer.parseInt(matcher.group(1)));
		}
		return ids;
	}

	/** A judge reply giving every pair of the request the same verdict. */
	public static String verdicts(LlmRequest request, String category, double confidence, String rationale) {
		StringBuilder json = new StringBuilder("{\"verdicts\":[");
		List<Integer> ids = pairIds(request);
		for (int i = 0; i < ids.size(); i++) {
			json.append(i == 0 ? "" : ",").append("{\"pairId\":").append(ids.get(i)).append(",\"category\":\"")
					.append(category).append("\",\"confidence\":").append(confidence).append(",\"rationale\":\"")
					.append(rationale).append("\"}");
		}
		return json.append("]}").toString();
	}

	/** The chunk ids tagged in a request's user prompt, in order. */
	public static List<Long> chunkIds(LlmRequest request) {
		Matcher matcher = CHUNK_ID.matcher(request.userPrompt());
		List<Long> ids = new ArrayList<>();
		while (matcher.find()) {
			ids.add(Long.parseLong(matcher.group(1)));
		}
		return ids;
	}

	/** A fact the scripted model reports for any chunk whose text contains its quote. */
	public record ScriptedFact(String quote, String entity, String attribute, String valueText, String valueType) {
	}

	/** A fact-extraction reply with every scripted fact whose quote is in one of the request's chunks. */
	public static String facts(LlmRequest request, List<ScriptedFact> facts) {
		List<String> items = new ArrayList<>();
		Matcher chunk = CHUNK_TEXT.matcher(request.userPrompt());
		while (chunk.find()) {
			for (ScriptedFact fact : facts) {
				if (chunk.group(2).contains(fact.quote())) {
					items.add("{\"chunkId\":" + chunk.group(1) + ",\"category\":\"POLICY_RULE\",\"entity\":\""
							+ fact.entity() + "\",\"attribute\":\"" + fact.attribute() + "\",\"qualifier\":\"\","
							+ "\"valueText\":\"" + fact.valueText() + "\",\"valueType\":\"" + fact.valueType()
							+ "\",\"quote\":\"" + fact.quote() + "\"}");
				}
			}
		}
		return "{\"facts\":[" + String.join(",", items) + "]}";
	}
}
