package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.service.text.DocumentTextExtractor;
import com.manish.consistency.service.text.DocxTextExtractor;
import com.manish.consistency.service.text.ExtractedChunk;
import com.manish.consistency.service.text.PdfTextExtractor;
import com.manish.consistency.service.text.SpreadsheetReader;
import com.manish.consistency.service.text.XlsxTextExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * Estimates what LLM fact extraction would cost for the local {@code samples/} folder, if it exists. Skipped (never
 * failed) on machines without the folder. Test-only: application code never reads sample or evaluation data.
 * <p>
 * Every sample is extracted, then chunk selection and batching run twice: with boilerplate removal (repeated
 * digit-free sentences sent once per document) and without. Tokens are estimated from characters; prices come from
 * {@code consistency.llm.pricing} in {@code application.yaml}, {@code application-local.yaml} or environment
 * variables, and the cost is shown only when both prices are set. The report is printed and written to
 * {@code build/llm-estimate.txt}.
 */
@EnabledIf("samplesPresent")
class LlmCostEstimateTest {

	private static final Path SAMPLES = Path.of("samples");
	private static final Path REPORT = Path.of("build", "llm-estimate.txt");

	/** Rough characters per token for English text. */
	private static final double CHARS_PER_TOKEN = 4.0;
	/** Input tokens added to every batch for the system prompt, instructions and output schema. */
	private static final int PROMPT_OVERHEAD_TOKENS = 800;
	/** Output tokens per input chunk token: JSON facts with verbatim quotes, plus low-effort thinking. */
	private static final double OUTPUT_RATIO = 0.5;
	/** Output tokens added to every batch for the JSON wrapper. */
	private static final int OUTPUT_OVERHEAD_TOKENS = 100;
	/** Requests above this many input tokens leave the price tier the configured prices assume. */
	private static final int PRICE_TIER_LIMIT_TOKENS = 100_000;

	private final Map<FileFormat, DocumentTextExtractor> extractors = Map.of(
			FileFormat.PDF, new PdfTextExtractor(),
			FileFormat.DOCX, new DocxTextExtractor(),
			FileFormat.XLSX, new XlsxTextExtractor(new SpreadsheetReader()));

	static boolean samplesPresent() {
		return Files.isDirectory(SAMPLES);
	}

	@Test
	void estimateTokensAndCost() throws IOException {
		AppProperties.Llm llm = llmProperties();
		LlmChunkSelector selector = new LlmChunkSelector(llm.batchMaxChars());

		Map<String, List<LlmChunk>> documents = extractAll();
		assertThat(documents).isNotEmpty();
		StringBuilder report = new StringBuilder();
		header(report, llm, documents.size());
		report.append(String.format("%-46s %6s %5s %6s | %4s %7s %5s %7s %7s | %4s %7s %7s%n", "file", "chunks",
				"sheet", "boiler", "btch", "chars", "kept", "in tok", "out tok", "btch", "in tok", "out tok"));
		report.append(String.format("%-46s %6s %5s %6s | %-36s | %-21s%n", "", "", "drop", "sent.",
				"  with boilerplate removal", "  without removal"));

		Totals with = new Totals();
		Totals without = new Totals();
		for (Map.Entry<String, List<LlmChunk>> document : documents.entrySet()) {
			List<LlmChunk> chunks = document.getValue();
			LlmChunkSelection filtered = selector.select(chunks);
			LlmChunkSelection unfiltered = selector.selectKeepingBoilerplate(chunks);
			Estimate e1 = with.add(filtered);
			Estimate e2 = without.add(unfiltered);
			report.append(String.format("%-46s %6d %5d %6d | %4d %7d %5s %7d %7d | %4d %7d %7d%n",
					shorten(document.getKey()), chunks.size(), filtered.spreadsheetChunksDropped(),
					filtered.boilerplateSentencesDropped(), filtered.batches().size(), filtered.charsAfter(),
					keptShare(filtered), e1.inputTokens(), e1.outputTokens(), unfiltered.batches().size(),
					e2.inputTokens(), e2.outputTokens()));
		}

		report.append("\nTOTALS\n");
		totals(report, "With boilerplate removal", with, llm.pricing());
		totals(report, "Without boilerplate removal", without, llm.pricing());
		long saved = without.inputTokens - with.inputTokens;
		report.append(String.format("Boilerplate removal saves %,d input tokens (%.1f%%) and %,d output tokens.%n",
				saved, 100.0 * saved / Math.max(1, without.inputTokens), without.outputTokens - with.outputTokens));
		if (!llm.pricing().isSet()) {
			report.append("Cost not shown: set consistency.llm.pricing.input-per-million and output-per-million.\n");
		}
		report.append(String.format("Largest batch: about %,d input tokens.%n", without.largestBatchInputTokens));
		if (without.largestBatchInputTokens >= PRICE_TIER_LIMIT_TOKENS) {
			report.append("WARNING: a batch reaches ").append(PRICE_TIER_LIMIT_TOKENS)
					.append(" input tokens, above the price tier the configured prices assume.\n");
		}

		String output = report.toString();
		System.out.println(output);
		Files.createDirectories(REPORT.getParent());
		Files.writeString(REPORT, output);
		assertThat(with.inputTokens).isLessThanOrEqualTo(without.inputTokens);
		assertThat(without.largestBatchInputTokens).isLessThan(PRICE_TIER_LIMIT_TOKENS);
	}

	private static void header(StringBuilder report, AppProperties.Llm llm, int files) {
		report.append("LLM cost estimate for ").append(files).append(" sample files\n")
				.append("Model: ").append(llm.extractionModel()).append(", effort ").append(llm.effort())
				.append(", batch limit ").append(llm.batchMaxChars()).append(" chars\n")
				.append(String.format("Assumptions: input tokens = batch chars / %.0f + %d per batch; "
						+ "output tokens = %.0f%% of chunk tokens + %d per batch.%n", CHARS_PER_TOKEN,
						PROMPT_OVERHEAD_TOKENS, OUTPUT_RATIO * 100, OUTPUT_OVERHEAD_TOKENS))
				.append("Spreadsheet chunks are never sent (code extracts them). Columns: sheet drop = spreadsheet "
						+ "chunks left out, boiler sent. = repeated digit-free sentences removed (each kept once), "
						+ "chars = chunk chars sent, kept = share of the non-spreadsheet text still sent.\n")
				.append("Pricing: ").append(llm.pricing().isSet()
						? String.format("$%.2f input / $%.2f output per million tokens",
								llm.pricing().inputPerMillion(), llm.pricing().outputPerMillion())
						: "not set")
				.append("\n\n");
	}

	private static void totals(StringBuilder report, String label, Totals totals, AppProperties.Pricing pricing) {
		report.append(String.format("%-28s %,5d batches, %,9d chunk chars, %,9d input tokens, %,9d output tokens",
				label + ":", totals.batches, totals.chunkChars, totals.inputTokens, totals.outputTokens));
		if (pricing.isSet()) {
			double cost = totals.inputTokens / 1_000_000.0 * pricing.inputPerMillion()
					+ totals.outputTokens / 1_000_000.0 * pricing.outputPerMillion();
			report.append(String.format(", cost $%.4f", cost));
		}
		report.append('\n');
	}

	/** Share of the non-spreadsheet text that is still sent after boilerplate removal. */
	private static String keptShare(LlmChunkSelection selection) {
		if (selection.charsBefore() == 0) {
			return "-";
		}
		return String.format("%.0f%%", 100.0 * selection.charsAfter() / selection.charsBefore());
	}

	private Map<String, List<LlmChunk>> extractAll() throws IOException {
		List<Path> files;
		try (Stream<Path> listing = Files.list(SAMPLES)) {
			files = listing.filter(path -> format(path) != null).sorted().toList();
		}
		Map<String, List<LlmChunk>> documents = new LinkedHashMap<>();
		for (Path file : files) {
			List<ExtractedChunk> extracted;
			try (InputStream in = Files.newInputStream(file)) {
				extracted = extractors.get(format(file)).extract(in);
			}
			List<LlmChunk> chunks = new ArrayList<>(extracted.size());
			for (int seq = 0; seq < extracted.size(); seq++) {
				ExtractedChunk chunk = extracted.get(seq);
				chunks.add(new LlmChunk(seq, chunk.locationType(), chunk.locationLabel(), chunk.text()));
			}
			documents.put(file.getFileName().toString(), chunks);
		}
		return documents;
	}

	/** Binds {@code consistency.llm} from environment variables, application-local.yaml and application.yaml. */
	private static AppProperties.Llm llmProperties() throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		sources.addLast(new SystemEnvironmentPropertySource(
				StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new HashMap<>(System.getenv())));
		YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
		for (String name : List.of("application-local.yaml", "application.yaml")) {
			ClassPathResource resource = new ClassPathResource(name);
			if (resource.exists()) {
				for (PropertySource<?> source : loader.load(name, resource)) {
					sources.addLast(source);
				}
			}
		}
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bindOrCreate("consistency", AppProperties.class).llm();
	}

	private static String shorten(String name) {
		return name.length() <= 46 ? name : name.substring(0, 45) + "…";
	}

	private static FileFormat format(Path file) {
		String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
		int dot = name.lastIndexOf('.');
		return dot < 0 ? null : FileFormat.fromExtension(name.substring(dot + 1)).orElse(null);
	}

	private record Estimate(long inputTokens, long outputTokens) {
	}

	private static final class Totals {

		long batches;
		long chunkChars;
		long inputTokens;
		long outputTokens;
		long largestBatchInputTokens;

		Estimate add(LlmChunkSelection selection) {
			long input = 0;
			long output = 0;
			for (LlmBatch batch : selection.batches()) {
				long batchInput = Math.round(Math.ceil(batch.text().length() / CHARS_PER_TOKEN))
						+ PROMPT_OVERHEAD_TOKENS;
				long batchOutput = Math.round(Math.ceil(batch.chunkChars() / CHARS_PER_TOKEN * OUTPUT_RATIO))
						+ OUTPUT_OVERHEAD_TOKENS;
				input += batchInput;
				output += batchOutput;
				largestBatchInputTokens = Math.max(largestBatchInputTokens, batchInput);
			}
			batches += selection.batches().size();
			chunkChars += selection.charsAfter();
			inputTokens += input;
			outputTokens += output;
			return new Estimate(input, output);
		}
	}
}
