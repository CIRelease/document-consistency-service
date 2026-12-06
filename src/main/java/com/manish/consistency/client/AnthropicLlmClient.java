package com.manish.consistency.client;

import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlock;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmTruncatedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the Claude Messages API with the official SDK. No tools are offered to the model. A request with an output
 * schema is sent as structured output ({@code output_config.format}), so the reply is JSON that follows it.
 * <p>
 * Sampling parameters such as temperature are not sent: the API version this SDK uses rejects them. Repeatable
 * answers come from the response cache instead. The SDK retries 408, 409, 429, 5xx and connection errors with
 * backoff, up to the configured number of retries.
 */
public class AnthropicLlmClient implements LlmClient, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(AnthropicLlmClient.class);

	/** Reads output schemas, which the application builds itself (never model or document text). */
	private static final JsonMapper SCHEMA_READER = JsonMapper.builder().build();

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
		OutputConfig.Builder outputConfig = OutputConfig.builder().effort(OutputConfig.Effort.of(request.effort()));
		if (request.hasOutputSchema()) {
			outputConfig.format(JsonOutputFormat.builder().schema(toSchema(request.outputSchema())).build());
		}
		return MessageCreateParams.builder()
				.model(request.model())
				.maxTokens(request.maxTokens())
				.system(request.systemPrompt())
				.addUserMessage(request.userPrompt())
				.outputConfig(outputConfig.build())
				.build();
	}

	/** The schema's top-level keywords ({@code type}, {@code properties}, …) as the SDK's open schema object. */
	private static JsonOutputFormat.Schema toSchema(String schemaJson) {
		Map<String, Object> schema = SCHEMA_READER.readValue(schemaJson, new TypeReference<Map<String, Object>>() {
		});
		JsonOutputFormat.Schema.Builder builder = JsonOutputFormat.Schema.builder();
		schema.forEach((name, value) -> builder.putAdditionalProperty(name, JsonValue.from(value)));
		return builder.build();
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
			throw new LlmTruncatedException(request.maxTokens());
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
