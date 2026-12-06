package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.manish.consistency.config.AppProperties;
import com.manish.consistency.controller.web.DisplayFormatter;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.service.text.ExtractedChunk;
import com.manish.consistency.service.text.Spreadsheet;
import com.manish.consistency.service.text.SpreadsheetReader;
import com.manish.consistency.service.text.XlsxTextExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/**
 * Runs spreadsheet fact extraction over every {@code .xlsx} in the local {@code samples/} folder, if it exists, and
 * reports per sheet: the fact count, how many are money and how many came from text cells, whether the sheet was read
 * as period-oriented, its title-row unit, how row labels were formed, and its first five facts. Fails if two facts of
 * one sheet share attribute and qualifier. Skipped (never failed) on machines without the folder. Test-only: application code
 * never reads sample or evaluation data, and nothing here is specific to a sample.
 * <p>
 * The report is printed and written to {@code build/spreadsheet-facts-report.txt}.
 */
@EnabledIf("samplesPresent")
class SpreadsheetFactsReportTest {

	private static final Path SAMPLES = Path.of("samples");
	private static final Path REPORT = Path.of("build", "spreadsheet-facts-report.txt");
	private static final int SHOWN_FACTS = 5;

	private final DisplayFormatter display = new DisplayFormatter(new AppProperties(
			new AppProperties.Storage("unused"),
			new AppProperties.Llm("unused", "model", "model", null, null, Duration.ofSeconds(1), 0, "low", 1000, 8192,
					true, new AppProperties.Pricing(null, null)),
			new AppProperties.Web("Europe/London"),
			new AppProperties.Extraction(false, 1, 1), AppProperties.Detection.defaults()));

	static boolean samplesPresent() {
		return Files.isDirectory(SAMPLES);
	}

	@Test
	void reportSpreadsheetFacts() throws IOException {
		List<Path> files;
		try (Stream<Path> listing = Files.list(SAMPLES)) {
			files = listing.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xlsx"))
					.sorted().toList();
		}
		StringBuilder summary = new StringBuilder();
		StringBuilder details = new StringBuilder();
		summary.append(String.format("%-48s %-28s %6s %6s %5s %-7s %-12s %s%n", "file", "sheet", "facts", "money",
				"text", "period", "sheet unit", "label"));
		int totalFacts = 0;
		int totalMoney = 0;
		List<String> duplicates = new ArrayList<>();
		for (Path file : files) {
			SpreadsheetFactExtractor.Result result = extract(file);
			String name = file.getFileName().toString();
			Map<String, Long> identities = result.facts().stream().collect(Collectors.groupingBy(
					fact -> fact.entity() + " | " + fact.attribute() + " | " + fact.qualifier(), Collectors.counting()));
			identities.forEach((identity, count) -> {
				if (count > 1) {
					duplicates.add(name + ": " + identity + " ×" + count);
				}
			});
			for (SpreadsheetFactExtractor.SheetSummary sheet : result.sheets()) {
				summary.append(String.format("%-48s %-28s %6d %6d %5d %-7s %-12s %s%n", name, sheet.sheet(),
						sheet.facts(), sheet.moneyFacts(), sheet.textValueFacts(), sheet.periodOriented() ? "yes" : "no",
						sheet.sheetUnit() == null ? "-" : sheet.sheetUnit(), sheet.labelRule()));
				totalFacts += sheet.facts();
				totalMoney += sheet.moneyFacts();
				details.append("\n=== ").append(name).append(" / ").append(sheet.sheet()).append(" ===\n");
				result.facts().stream().filter(fact -> fact.entity().equals(sheet.sheet())).limit(SHOWN_FACTS)
						.forEach(fact -> details.append(line(fact)).append('\n'));
			}
			details.append("(").append(result.skipped()).append(" number or date cells skipped in ").append(name)
					.append(")\n");
		}
		summary.append(String.format("%nTotal: %d facts, %d money, from %d workbooks%n", totalFacts, totalMoney,
				files.size()));
		String report = summary + details.toString();
		Files.createDirectories(REPORT.getParent());
		Files.writeString(REPORT, report);
		System.out.println(report);
		assertThat(totalFacts).isPositive();
		assertThat(duplicates).as("facts of one sheet sharing attribute and qualifier").isEmpty();
	}

	private static SpreadsheetFactExtractor.Result extract(Path file) throws IOException {
		List<ExtractedChunk> extracted;
		try (InputStream in = Files.newInputStream(file)) {
			extracted = new XlsxTextExtractor(new SpreadsheetReader()).extract(in);
		}
		List<LlmChunk> chunks = new ArrayList<>();
		for (int i = 0; i < extracted.size(); i++) {
			ExtractedChunk chunk = extracted.get(i);
			chunks.add(new LlmChunk(i + 1, chunk.locationType(), chunk.locationLabel(), chunk.text()));
		}
		Spreadsheet spreadsheet;
		try (InputStream in = Files.newInputStream(file)) {
			spreadsheet = new SpreadsheetReader().read(in);
		}
		return new SpreadsheetFactExtractor().extract(spreadsheet, chunks);
	}

	/** attribute | qualifier | value as written | normalised value */
	private String line(ExtractedFact fact) {
		FactResponse response = new FactResponse(0, fact.chunkId(), null, "", fact.category(), fact.entity(),
				fact.attribute(), fact.attributeKey(), fact.qualifier(), fact.value().text(), fact.value().type(),
				fact.value().number(), fact.value().unit(), fact.value().date(), fact.value().durationMonths(),
				fact.quote(), fact.source(), FactStatus.PENDING);
		String normalised = fact.value().type() == FactValueType.TEXT ? "(text)" : display.normalisedValue(response);
		return "  " + fact.attribute() + " | " + fact.qualifier() + " | " + fact.value().text() + " | " + normalised;
	}
}
