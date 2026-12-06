package com.manish.consistency.service.conflict;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.CachingLlmClient;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.client.LlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.client.PersonalDataMaskingLlmClient;
import com.manish.consistency.client.UnavailableLlmClient;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.LlmUnavailableException;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.service.document.DocumentDecisionService;
import com.manish.consistency.service.document.DocumentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Measures conflict detection over the local {@code samples/} folder: for each document in filename order, the
 * candidate pairs, the pairs skipped by each rule and the pairs sent to the judge. Every document is accepted after
 * its check (open conflicts resolved as "both valid"), so each one is compared with all the earlier ones.
 * <p>
 * Fact extraction replies are replayed from the local {@code llm-cache/} through the same masking and cache
 * decorators as production, with no API call: a document whose replies are not cached has only its spreadsheet
 * facts. The judge is scripted (every pair AMBIGUOUS), since only the counts before the judge are measured.
 * <p>
 * Runs only with {@code DETECTION_REPORT=1} and both folders present; it uses its own workspace. Test-only:
 * application code never reads sample or evaluation data. The report is printed and written to
 * {@code build/detection-counts-report.txt}.
 */
@IntegrationTest
@EnabledIfEnvironmentVariable(named = "DETECTION_REPORT", matches = "1")
@EnabledIf("foldersPresent")
class DetectionCountsReportTest {

	private static final Path SAMPLES = Path.of("samples");
	private static final Path CACHE = Path.of("llm-cache");
	private static final Path REPORT = Path.of("build", "detection-counts-report.txt");
	private static final String ANALYST = "Report Runner";

	@Autowired
	private DocumentService documentService;

	@Autowired
	private DocumentDecisionService decisionService;

	@Autowired
	private ConflictService conflictService;

	@Autowired
	private ConflictResolutionService resolutionService;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private FakeLlmClient llm;

	@Autowired
	private JsonMapper jsonMapper;

	@Autowired
	private JdbcTemplate jdbc;

	static boolean foldersPresent() {
		return Files.isDirectory(SAMPLES) && Files.isDirectory(CACHE);
	}

	@AfterEach
	void tearDown() {
		llm.reset();
	}

	@Test
	void reportDetectionCounts() throws IOException {
		LlmClient replay = new PersonalDataMaskingLlmClient(new CachingLlmClient(
				new UnavailableLlmClient("not cached"), CACHE, jsonMapper, Clock.systemUTC()));
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "AMBIGUOUS", 0.5, "Report run.")
				: replayed(replay, request));
		long workspaceId = newWorkspace();

		List<Path> files;
		try (Stream<Path> listing = Files.list(SAMPLES)) {
			files = listing.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(pdf|docx|xlsx)"))
					.sorted().toList();
		}
		StringBuilder report = new StringBuilder(String.format("%-48s %6s %6s %6s %6s %6s %6s  %s%n", "document",
				"facts", "pool", "cands", "rules", "judge", "capped", "skipped by rule"));
		Totals totals = new Totals();
		for (Path file : files) {
			String name = file.getFileName().toString();
			DocumentResponse document = documentService.upload(workspaceId,
					new MockMultipartFile("file", name, null, Files.readAllBytes(file)), ANALYST);
			if (documentService.get(document.id()).status() != DocumentStatus.REVIEW_REQUIRED) {
				report.append(String.format("%-48s %s%n", name, documentService.get(document.id()).status()));
				continue;
			}
			JsonNode counts = detectionCounts(document.id());
			Map<String, Integer> byReason = new TreeMap<>();
			counts.get("skippedByReason").properties().forEach(e -> byReason.put(e.getKey(), e.getValue().asInt()));
			int sent = counts.get("judged").asInt() + counts.get("judgeFailed").asInt();
			report.append(String.format("%-48s %6d %6d %6d %6d %6d %6d  %s%n", name,
					counts.get("factsChecked").asInt(), counts.get("poolSize").asInt(), counts.get("candidates").asInt(),
					counts.get("skippedByRule").asInt(), sent, counts.get("notJudged").asInt(), byReason));
			totals.add(counts, sent, byReason);
			acceptEverything(document.id());
		}
		report.append(String.format("%-48s %6s %6s %6d %6d %6d %6d  %s%n", "TOTAL", "", "", totals.candidates,
				totals.skipped, totals.sent, totals.capped, totals.byReason));

		Files.createDirectories(REPORT.getParent());
		Files.writeString(REPORT, report);
		System.out.println(report);
		assertThat(files).isNotEmpty();
	}

	/** The cached extraction reply, or no facts when this request was never answered live. */
	private static String replayed(LlmClient replay, LlmRequest request) {
		try {
			return replay.complete(request).text();
		}
		catch (LlmUnavailableException ex) {
			return FakeLlmClient.NO_FACTS;
		}
	}

	private JsonNode detectionCounts(long documentId) {
		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(documentId);
		AuditEvent detected = events.stream()
				.filter(event -> event.getEventType() == AuditEventType.CONFLICTS_DETECTED)
				.reduce((first, second) -> second).orElseThrow();
		return jsonMapper.readTree(detected.getPayload());
	}

	private void acceptEverything(long documentId) {
		for (ConflictResponse conflict : conflictService.listForDocument(documentId)) {
			if (conflict.status() == ConflictStatus.OPEN) {
				resolutionService.resolve(conflict.id(),
						new ResolutionRequest(ConflictResolution.BOTH_VALID, null, null), ANALYST);
			}
		}
		decisionService.accept(documentId, ANALYST);
	}

	private long newWorkspace() {
		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			PreparedStatement statement = connection.prepareStatement(
					"INSERT INTO workspace (name, created_at) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS);
			statement.setString(1, "Detection report " + Instant.now());
			statement.setTimestamp(2, Timestamp.from(Instant.now()));
			return statement;
		}, key);
		return key.getKey().longValue();
	}

	private static final class Totals {

		int candidates;
		int skipped;
		int sent;
		int capped;
		final Map<String, Integer> byReason = new TreeMap<>();

		void add(JsonNode counts, int sentNow, Map<String, Integer> reasons) {
			candidates += counts.get("candidates").asInt();
			skipped += counts.get("skippedByRule").asInt();
			sent += sentNow;
			capped += counts.get("notJudged").asInt();
			reasons.forEach((reason, n) -> byReason.merge(reason, n, Integer::sum));
		}
	}
}
