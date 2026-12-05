package com.manish.consistency.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.client.LlmResponse;

/**
 * A programmable {@link LlmClient} for tests: never touches the network. By default every request gets
 * {@value #NO_FACTS}. Tests set a responder (which may also throw) and reset it afterwards, because integration
 * tests share one application context.
 */
public class FakeLlmClient implements LlmClient {

	public static final String NO_FACTS = "{\"facts\":[]}";
	public static final String MODEL = "fake-model";

	private static final Pattern CHUNK_ID = Pattern.compile("<chunk id=\"(\\d+)\"");

	private volatile Function<LlmRequest, String> responder = request -> NO_FACTS;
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
		responder = request -> NO_FACTS;
		requests.clear();
		evictions.clear();
	}

	public List<LlmRequest> requests() {
		return List.copyOf(requests);
	}

	public List<LlmRequest> evictions() {
		return List.copyOf(evictions);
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
}
