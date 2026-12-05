package com.manish.consistency.client;

import java.time.Duration;
import java.util.stream.Collectors;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlock;
import com.manish.consistency.exception.LlmCallException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Calls the Claude Messages API with the official SDK. No tools are offered to the model.
 * <p>
 * Sampling parameters such as temperature are not sent: the API version this SDK uses rejects them. Repeatable
 * answers come from the response cache instead. The SDK retries 408, 409, 429, 5xx and connection errors with
 * backoff, up to the configured number of retries.
 */
public class AnthropicLlmClient implements LlmClient, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(AnthropicLlmClient.class);

	private final AnthropicClient client;

	public AnthropicLlmClient(String apiKey, Duration timeout, int maxRetries) {
		this(AnthropicOkHttpClient.builder()
				.apiKey(apiKey)
				.timeout(timeout)
				.maxRetries(maxRetries)
				.build());
	}

	AnthropicLlmClient(AnthropicClient client) {
		this.client = client;
	}

	@Override
	public LlmResponse complete(LlmRequest request) {
		long started = System.nanoTime();
		Message message;
		try {
			message = client.messages().create(toParams(request));
		}
		catch (AnthropicServiceException ex) {
			log.error("LLM call failed: model={} status={} after {} ms", request.model(), ex.statusCode(),
					elapsedMillis(started), ex);
			throw new LlmCallException("LLM call failed with HTTP status " + ex.statusCode(), ex);
		}
		catch (AnthropicIoException ex) {
			log.error("LLM call failed: model={} connection error after {} ms", request.model(),
					elapsedMillis(started), ex);
			throw new LlmCallException("LLM call failed: could not reach the API", ex);
		}
		catch (AnthropicException ex) {
			log.error("LLM call failed: model={} after {} ms", request.model(), elapsedMillis(started), ex);
			throw new LlmCallException("LLM call failed", ex);
		}
		return toResponse(request, message, elapsedMillis(started));
	}

	static MessageCreateParams toParams(LlmRequest request) {
		return MessageCreateParams.builder()
				.model(request.model())
				.maxTokens(request.maxTokens())
				.system(request.systemPrompt())
				.addUserMessage(request.userPrompt())
				.outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(request.effort())).build())
				.build();
	}

	private static LlmResponse toResponse(LlmRequest request, Message message, long millis) {
		long inputTokens = message.usage().inputTokens();
		long outputTokens = message.usage().outputTokens();
		String model = message.model().asString();
		String stopReason = message.stopReason().map(StopReason::toString).orElse("none");
		log.debug("LLM call: model={} promptVersion={} duration={} ms inputTokens={} outputTokens={} stop={} cache=miss",
				model, request.promptVersion(), millis, inputTokens, outputTokens, stopReason);

		if (message.stopReason().filter(StopReason.REFUSAL::equals).isPresent()) {
			log.warn("LLM refused the request: model={} promptVersion={}", model, request.promptVersion());
			throw new LlmCallException("The model declined the request");
		}
		if (message.stopReason().filter(StopReason.MAX_TOKENS::equals).isPresent()) {
			log.warn("LLM reply truncated at maxTokens={}: model={} promptVersion={}", request.maxTokens(), model,
					request.promptVersion());
			throw new LlmCallException("The reply was truncated at " + request.maxTokens() + " output tokens");
		}
		String text = message.content().stream()
				.flatMap(block -> block.text().stream())
				.map(TextBlock::text)
				.collect(Collectors.joining());
		if (text.isBlank()) {
			log.warn("LLM reply had no text: model={} promptVersion={} stop={}", model, request.promptVersion(),
					stopReason);
			throw new LlmCallException("The reply contained no text");
		}
		return new LlmResponse(text, inputTokens, outputTokens, model, false);
	}

	private static long elapsedMillis(long started) {
		return (System.nanoTime() - started) / 1_000_000;
	}

	@Override
	public void close() {
		client.close();
	}
}
