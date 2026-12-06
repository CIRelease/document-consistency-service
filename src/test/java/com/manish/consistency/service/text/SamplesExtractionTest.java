package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.document.LocationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/**
 * Runs every extractor over the local {@code samples/} folder, if it exists, and prints a report. Skipped (never
 * failed) on machines without the folder. Test-only: application code never reads sample or evaluation data.
 * <p>
 * The report is printed to stdout and written to {@code build/samples-report.txt}.
 */
@EnabledIf("samplesPresent")
class SamplesExtractionTest {

	private static final Path SAMPLES = Path.of("samples");
	private static final Path REPORT = Path.of("build", "samples-report.txt");

	/** Files whose table or sheet chunks are printed in full, to review the header logic by eye. */
	private static final List<String> SHOW_TABLES = List.of(
			"24_Management_Accounts_FY2026.xlsx",
			"15_Supplier_Register_Jan2026.xlsx",
			"25_Project_Lantern_IC_Paper_Jan2026.docx");

	/** File and values whose presence is reported (exact numbers, not parts of longer numbers). */
	private static final String VALUE_CHECK_FILE = "25_Project_Lantern_IC_Paper_Jan2026.docx";
	private static final List<String> VALUE_CHECKS = List.of("1.41", "1.3");

	private final Map<FileFormat, DocumentTextExtractor> extractors = Map.of(
			FileFormat.PDF, new PdfTextExtractor(),
			FileFormat.DOCX, new DocxTextExtractor(),
			FileFormat.XLSX, new XlsxTextExtractor(new SpreadsheetReader()));

	static boolean samplesPresent() {
		return Files.isDirectory(SAMPLES);
	}

	@Test
	void everySampleYieldsChunks() throws IOException {
		List<Path> files;
		try (Stream<Path> listing = Files.list(SAMPLES)) {
			files = listing.filter(path -> format(path) != null).sorted().toList();
		}
		StringBuilder report = new StringBuilder();
		StringBuilder details = new StringBuilder();
		for (Path file : files) {
			List<ExtractedChunk> chunks;
			try (InputStream in = Files.newInputStream(file)) {
				chunks = extractors.get(format(file)).extract(in);
			}
			String name = file.getFileName().toString();
			assertThat(chunks).as(name).isNotEmpty();

			ExtractedChunk first = chunks.get(0);
			report.append(String.format("%-48s %4d chunks | %s | %s%n", name, chunks.size(), first.locationLabel(),
					preview(first.text())));

			if (SHOW_TABLES.contains(name)) {
				details.append("\n=== ").append(name).append(": three table/sheet chunks ===\n");
				for (ExtractedChunk chunk : tableChunks(chunks)) {
					details.append("[").append(chunk.locationLabel()).append("]\n").append(chunk.text()).append("\n\n");
				}
			}
			if (name.equals(VALUE_CHECK_FILE)) {
				details.append("=== ").append(name).append(": value check ===\n");
				for (String value : VALUE_CHECKS) {
					Pattern exact = Pattern.compile("(?<![\\d.])" + Pattern.quote(value) + "(?![\\d])");
					List<ExtractedChunk> matches = chunks.stream()
							.filter(chunk -> exact.matcher(chunk.text()).find()).toList();
					details.append(value).append(": ")
							.append(matches.isEmpty() ? "NOT FOUND" : "found in " + matches.size() + " chunk(s)")
							.append("\n");
					for (ExtractedChunk match : matches) {
						long occurrences = exact.matcher(match.text()).results().count();
						details.append("  [").append(match.locationLabel()).append("] ").append(occurrences)
								.append(" occurrence(s): ").append(match.text().replace('\n', ' ')).append("\n");
					}
				}
			}
		}
		String output = report.append(details).toString();
		System.out.println(output);
		Files.createDirectories(REPORT.getParent());
		Files.writeString(REPORT, output);
	}

	/** The header chunk of the first table or sheet that has one, plus the next two rows; else the first three. */
	private static List<ExtractedChunk> tableChunks(List<ExtractedChunk> chunks) {
		List<ExtractedChunk> tables = chunks.stream()
				.filter(c -> c.locationType() == LocationType.TABLE_CELL || c.locationType() == LocationType.SHEET_CELL)
				.toList();
		int start = 0;
		for (int i = 0; i < tables.size(); i++) {
			if (tables.get(i).locationLabel().endsWith("(header)")) {
				start = i;
				break;
			}
		}
		return new ArrayList<>(tables.subList(start, Math.min(start + 3, tables.size())));
	}

	private static String preview(String text) {
		String oneLine = text.replace('\n', ' ');
		return oneLine.length() <= 120 ? oneLine : oneLine.substring(0, 120) + "…";
	}

	private static FileFormat format(Path file) {
		String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
		int dot = name.lastIndexOf('.');
		return dot < 0 ? null : FileFormat.fromExtension(name.substring(dot + 1)).orElse(null);
	}
}
