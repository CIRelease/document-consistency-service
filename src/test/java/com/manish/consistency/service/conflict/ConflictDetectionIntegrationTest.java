package com.manish.consistency.service.conflict;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.controller.web.AnalystSessionTestSupport;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.ConflictCategory;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.conflict.DetectionMethod;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.service.document.DocumentDecisionService;
import com.manish.consistency.service.document.DocumentService;
import com.manish.consistency.service.document.ReviewScenario;
import com.manish.consistency.service.document.ReviewScenario.Subject;
import com.manish.consistency.service.document.TestFiles;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Upload → text → facts → conflict detection (synchronous in tests) with a scripted LLM: stored conflicts, document
 * status, audit events, fact terms, the REST endpoint and the document page.
 * <p>
 * Nothing makes a fact CURRENT before the review step exists, so the cross-document test sets it with SQL and puts
 * it back afterwards: tests share one schema, and a CURRENT fact would be in every later upload's pool.
 */
@IntegrationTest
class ConflictDetectionIntegrationTest {

	private static final String RATIONALE = "Both state the same allowance with different values.";
	private static final String DAILY = "Business travel meals are reimbursed up to a daily maximum of £35 per day.";
	private static final String RATE = "Meal allowance when more than 5 hours away: £30 per day.";

	@Autowired
	private DocumentService documentService;

	@Autowired
	private ConflictService conflictService;

	@Autowired
	private ConflictResolutionService resolutionService;

	@Autowired
	private DocumentDecisionService decisionService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private FakeLlmClient llm;

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JdbcTemplate jdbc;

	private long workspaceId;
	private final List<Long> madeCurrent = new ArrayList<>();

	@BeforeEach
	void setUp() {
		workspaceId = workspaceService.defaultWorkspaceId();
		llm.reset();
	}

	@AfterEach
	void tearDown() {
		llm.reset();
		for (long documentId : madeCurrent) {
			jdbc.update("UPDATE fact SET status = 'SUPERSEDED' WHERE document_id = ? AND status = 'CURRENT'",
					documentId);
		}
		madeCurrent.clear();
	}

	@Test
	void conflictWithACurrentFactOfAnotherDocumentIsStoredAndTheDocumentNeedsReview() {
		String subject = "Contractor " + TestFiles.unique().substring(0, 8).replaceAll("\\d", "x") + " agreements";
		String existingQuote = "The notice period for " + subject + " is 3 months.";
		String newQuote = "Under the new terms the notice period for " + subject + " is 1 month.";
		Fact[] facts = {
				new Fact(existingQuote, subject, "notice period", "", "3 months", "DURATION"),
				new Fact(newQuote, subject, "notice period", "", "1 month", "DURATION") };
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE)
				: facts(request, facts));

		long existing = upload("terms-old.docx", existingQuote);
		makeCurrent(existing);
		long id = upload("terms-new.docx", newQuote);

		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		List<ConflictResponse> conflicts = conflictService.listForDocument(id);
		assertThat(conflicts).singleElement().satisfies(conflict -> {
			assertThat(conflict.scope()).isEqualTo(ConflictScope.CROSS_DOCUMENT);
			assertThat(conflict.status()).isEqualTo(ConflictStatus.OPEN);
			assertThat(conflict.proposedCategory()).isEqualTo(ConflictCategory.CONTRADICTION);
			assertThat(conflict.confidence()).isEqualByComparingTo("0.90");
			assertThat(conflict.rationale()).isEqualTo(RATIONALE);
			assertThat(conflict.detectionMethod()).isEqualTo(DetectionMethod.LLM_JUDGE);
			assertThat(conflict.similarity()).isEqualByComparingTo("1.000");
			assertThat(conflict.fact().documentId()).isEqualTo(id);
			assertThat(conflict.fact().fact().valueText()).isEqualTo("1 month");
			assertThat(conflict.fact().fact().quote()).isEqualTo(newQuote);
			assertThat(conflict.otherFact().documentId()).isEqualTo(existing);
			assertThat(conflict.otherFact().documentFilename()).isEqualTo("terms-old.docx");
			assertThat(conflict.otherFact().fact().quote()).isEqualTo(existingQuote);
		});

		LlmRequest judgeRequest = llm.requests().stream().filter(FakeLlmClient::isJudge).findFirst().orElseThrow();
		assertThat(judgeRequest.userPrompt()).contains(existingQuote, newQuote, "terms-old.docx", "terms-new.docx");

		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(id);
		assertThat(events).extracting(AuditEvent::getEventType).endsWith(AuditEventType.CONFLICTS_DETECTED);
		assertThat(compact(events.getLast().getPayload()))
				.contains("\"candidates\":1", "\"judged\":1", "\"open\":1", "\"crossDocument\":1",
						"\"autoDismissed\":0")
				.doesNotContain("notice period", "month");

		assertThat(mvc.get().uri("/api/v1/documents/{id}/conflicts", id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].scope", v -> v.assertThat().isEqualTo("CROSS_DOCUMENT"))
				.hasPathSatisfying("$[0].proposedCategory", v -> v.assertThat().isEqualTo("CONTRADICTION"))
				.hasPathSatisfying("$[0].fact.fact.quote", v -> v.assertThat().isEqualTo(newQuote))
				.hasPathSatisfying("$[0].otherFact.documentFilename", v -> v.assertThat().isEqualTo("terms-old.docx"))
				.hasPathSatisfying("$[0].otherFact.fact.quote", v -> v.assertThat().isEqualTo(existingQuote));
		assertThat(mvc.get().uri("/documents/{id}", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("Against the repository (1)", "Contradiction", "90% confidence", "terms-old.docx",
						"3 months", "1 month", RATIONALE, "1 conflict still open");
	}

	@Test
	void withinDocumentContradictionWithDifferentAttributeKeysIsFound() {
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "CONTRADICTION", 0.8, RATIONALE)
				: facts(request, mealAllowance()));

		long id = upload("handbook.docx", DAILY, "Unrelated text.", RATE);

		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(conflictService.listForDocument(id)).singleElement().satisfies(conflict -> {
			assertThat(conflict.scope()).isEqualTo(ConflictScope.WITHIN_DOCUMENT);
			assertThat(conflict.status()).isEqualTo(ConflictStatus.OPEN);
			assertThat(conflict.proposedCategory()).isEqualTo(ConflictCategory.CONTRADICTION);
			assertThat(conflict.fact().documentId()).isEqualTo(id);
			assertThat(conflict.otherFact().documentId()).isEqualTo(id);
			assertThat(List.of(conflict.fact().fact().valueText(), conflict.otherFact().fact().valueText()))
					.containsExactlyInAnyOrder("£35 per day", "£30 per day");
			assertThat(conflict.similarity()).isGreaterThanOrEqualTo(new java.math.BigDecimal("0.300"));
		});
		assertThat(mvc.get().uri("/documents/{id}", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("Within this document", DAILY, RATE);
	}

	/**
	 * The second shape of the meal pair: the organisation as entity and the basis only in the qualifier. Extraction
	 * moves "per day" into the value (35 GBP/day, no qualifier), so the pair reaches the judge.
	 */
	@Test
	void mealAllowanceWithTheBasisInTheQualifierIsFound() {
		String daily = "Meals while travelling on business are reimbursed up to £35 per day.";
		Fact[] facts = {
				new Fact(daily, "Company", "meal allowance", "per day", "£35", "MONEY"),
				new Fact(RATE, "Meal allowance (more than 5 hours away)", "rate or limit", "", "£30 per day", "MONEY") };
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "CONTRADICTION", 0.8, RATIONALE)
				: facts(request, facts));

		long id = upload("handbook-e.docx", daily, RATE);

		assertThat(documentService.listFacts(id)).anySatisfy(fact -> {
			assertThat(fact.valueText()).isEqualTo("£35");
			assertThat(fact.valueUnit()).isEqualTo("GBP/day");
			assertThat(fact.qualifier()).isNull();
		});
		assertThat(conflictService.listForDocument(id)).singleElement().satisfies(conflict -> {
			assertThat(conflict.scope()).isEqualTo(ConflictScope.WITHIN_DOCUMENT);
			assertThat(conflict.proposedCategory()).isEqualTo(ConflictCategory.CONTRADICTION);
		});
	}

	/**
	 * A change announced with a synonym, a value with trailing words and an effective date: the attributes share a
	 * term, the TEXT value and the effective-from qualifier rule nothing out, so the judge sees the pair.
	 */
	@Test
	void synonymEntitlementWithAnEffectiveDateReachesTheJudge() {
		String existingQuote = "Full-time staff receive 20 days of paid holiday in each holiday year.";
		String newQuote = "From 1 January 2027 standard annual leave rises to 22 days plus public holidays.";
		Fact[] facts = {
				new Fact(existingQuote, "paid holiday", "full-time entitlement", "each holiday year", "20 days",
						"DURATION"),
				new Fact(newQuote, "standard annual leave", "annual leave entitlement", "from 1 January 2027",
						"22 days plus public holidays", "DURATION") };
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE)
				: facts(request, facts));

		long existing = upload("holiday-policy.docx", existingQuote);
		makeCurrent(existing);
		long id = upload("leave-memo.docx", newQuote);

		assertThat(conflictService.listForDocument(id))
				.filteredOn(conflict -> conflict.otherFact().documentId() == existing)
				.singleElement().satisfies(conflict -> {
					assertThat(conflict.scope()).isEqualTo(ConflictScope.CROSS_DOCUMENT);
					assertThat(conflict.detectionMethod()).isEqualTo(DetectionMethod.LLM_JUDGE);
					assertThat(conflict.fact().fact().valueText()).isEqualTo("22 days plus public holidays");
					assertThat(conflict.otherFact().fact().valueText()).isEqualTo("20 days");
				});
		assertThat(llm.requests()).filteredOn(FakeLlmClient::isJudge)
				.anySatisfy(request -> assertThat(request.userPrompt()).contains(existingQuote, newQuote));
	}

	@Test
	void documentWithoutCandidatesStillNeedsReview() {
		llm.respondWith(request -> facts(request,
				new Fact("Staff receive 25 days of annual leave.", "Staff", "annual leave entitlement", "", "25 days",
						"DURATION"),
				new Fact("The fuel card limit is £150.", "Company car", "fuel card limit", "", "£150", "MONEY")));

		long id = upload("mixed.docx", "Staff receive 25 days of annual leave.", "The fuel card limit is £150.");

		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(conflictService.listForDocument(id)).isEmpty();
		assertThat(llm.requests()).noneMatch(FakeLlmClient::isJudge);
		assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(id).getLast().getEventType())
				.isEqualTo(AuditEventType.CONFLICTS_DETECTED);
		assertThat(mvc.get().uri("/documents/{id}", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("No conflicts found.");
	}

	@Test
	void confidentNotAConflictIsDismissedAutomaticallyButALowConfidenceOneStaysOpen() {
		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "NOT_A_CONFLICT", 0.9, RATIONALE)
				: facts(request, mealAllowance()));
		long confident = upload("handbook-a.docx", DAILY, RATE);

		llm.respondWith(request -> FakeLlmClient.isJudge(request)
				? FakeLlmClient.verdicts(request, "NOT_A_CONFLICT", 0.5, RATIONALE)
				: facts(request, mealAllowance()));
		long unsure = upload("handbook-b.docx", DAILY, RATE);

		assertThat(conflictService.listForDocument(confident)).singleElement()
				.satisfies(conflict -> assertThat(conflict.status()).isEqualTo(ConflictStatus.AUTO_DISMISSED));
		assertThat(conflictService.listForDocument(unsure)).singleElement().satisfies(conflict -> {
			assertThat(conflict.status()).isEqualTo(ConflictStatus.OPEN);
			assertThat(conflict.proposedCategory()).isEqualTo(ConflictCategory.NOT_A_CONFLICT);
		});
		assertThat(compact(auditEventRepository.findByDocumentIdOrderByIdAsc(confident).getLast().getPayload()))
				.contains("\"open\":0", "\"autoDismissed\":1");
		assertThat(mvc.get().uri("/documents/{id}", confident)
				.session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("No conflicts found", "1 pair dismissed automatically")
				.doesNotContain(RATE);
		assertThat(mvc.get().uri("/documents/{id}/dismissed", confident)
				.session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("Dismissed automatically", "Not a conflict", RATE, DAILY);
	}

	@Test
	void judgeFailureLeavesPairsAmbiguousAndTheDocumentStillNeedsReview() {
		llm.respondWith(request -> {
			if (FakeLlmClient.isJudge(request)) {
				throw new LlmCallException("LLM call failed with HTTP status 529");
			}
			return facts(request, mealAllowance());
		});

		long id = upload("handbook-c.docx", DAILY, RATE);

		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(conflictService.listForDocument(id)).singleElement().satisfies(conflict -> {
			assertThat(conflict.proposedCategory()).isEqualTo(ConflictCategory.AMBIGUOUS);
			assertThat(conflict.detectionMethod()).isEqualTo(DetectionMethod.JUDGE_FAILED);
			assertThat(conflict.status()).isEqualTo(ConflictStatus.OPEN);
			assertThat(conflict.confidence()).isNull();
		});
		assertThat(compact(auditEventRepository.findByDocumentIdOrderByIdAsc(id).getLast().getPayload()))
				.contains("\"judgeFailed\":1", "\"open\":1");
	}

	@Test
	void factTermsAreWrittenWithTheFacts() {
		llm.respondWith(request -> facts(request, mealAllowance()));

		long id = upload("handbook-d.docx", RATE);

		List<String> terms = jdbc.queryForList("SELECT ft.term FROM fact_term ft JOIN fact f ON f.id = ft.fact_id "
				+ "WHERE f.document_id = ? AND ft.workspace_id = ? ORDER BY ft.term", String.class, id, workspaceId);
		assertThat(terms).containsExactly("allowance", "away", "hour", "meal", "rate");
	}

	/**
	 * Only CURRENT facts of other documents are compared. Each case is set up through the real decision flow, with
	 * subjects of random words so no other test's facts can match.
	 */
	@Test
	void supersededIncorrectAndDiscardedFactsAreNeverCompared() {
		ReviewScenario scenario = new ReviewScenario(documentService, decisionService, conflictService, llm,
				workspaceService.defaultWorkspaceId());

		// SUPERSEDED: the old fact was replaced; a new upload is compared with its replacement only.
		Subject superseded = scenario.subject();
		long old = scenario.factId(scenario.uploadAccepted("old.docx", superseded, "£30"), "£30");
		long replacingDoc = scenario.upload("replacing.docx", superseded, "£35");
		resolve(scenario.onlyConflict(replacingDoc, ConflictScope.CROSS_DOCUMENT), ConflictResolution.KEEP_NEW);
		decisionService.accept(replacingDoc, ReviewScenario.ANALYST);
		long laterDoc = scenario.upload("later.docx", superseded, "£40");

		// INCORRECT: the new fact lost to the existing one; a new upload is compared with the existing one only.
		Subject incorrect = scenario.subject();
		long kept = scenario.factId(scenario.uploadAccepted("kept.docx", incorrect, "£30"), "£30");
		long losingDoc = scenario.upload("losing.docx", incorrect, "£35");
		resolve(scenario.onlyConflict(losingDoc, ConflictScope.CROSS_DOCUMENT), ConflictResolution.KEEP_EXISTING);
		decisionService.accept(losingDoc, ReviewScenario.ANALYST);
		long laterDoc2 = scenario.upload("later2.docx", incorrect, "£40");

		// DISCARDED: the document was rejected; nothing is left to compare with.
		Subject discarded = scenario.subject();
		long rejectedDoc = scenario.upload("rejected.docx", discarded, "£35");
		decisionService.reject(rejectedDoc, "Wrong file.", ReviewScenario.ANALYST);
		long laterDoc3 = scenario.upload("later3.docx", discarded, "£40");

		assertThat(otherFacts(laterDoc)).containsExactly(scenario.factId(replacingDoc, "£35")).doesNotContain(old);
		assertThat(otherFacts(laterDoc2)).containsExactly(kept).doesNotContain(scenario.factId(losingDoc, "£35"));
		assertThat(otherFacts(laterDoc3)).isEmpty();
	}

	private List<Long> otherFacts(long documentId) {
		return conflictService.listForDocument(documentId).stream()
				.filter(c -> c.scope() == ConflictScope.CROSS_DOCUMENT)
				.map(c -> c.otherFact().fact().id())
				.toList();
	}

	private void resolve(ConflictResponse conflict, ConflictResolution resolution) {
		resolutionService.resolve(conflict.id(), new ResolutionRequest(resolution, null, null),
				ReviewScenario.ANALYST);
	}

	@Test
	void conflictsOfAnUnknownDocumentAreNotFound() {
		assertThat(mvc.get().uri("/api/v1/documents/{id}/conflicts", 999_999)).hasStatus(404);
	}

	private static Fact[] mealAllowance() {
		return new Fact[] {
				new Fact(DAILY, "Business travel meal allowance", "daily maximum", "", "£35 per day", "MONEY"),
				new Fact(RATE, "Meal allowance (more than 5 hours away)", "rate", "", "£30 per day", "MONEY") };
	}

	/** MySQL stores JSON as {"open": 1, ...}; without the spaces, assertions can match "open":1. */
	private static String compact(String json) {
		return json.replace(": ", ":");
	}

	private void makeCurrent(long documentId) {
		jdbc.update("UPDATE fact SET status = 'CURRENT' WHERE document_id = ?", documentId);
		jdbc.update("UPDATE document SET status = 'ACCEPTED' WHERE id = ?", documentId);
		madeCurrent.add(documentId);
	}

	/** Each paragraph is a chunk; a marker paragraph keeps the file's content hash unique. */
	private long upload(String filename, String... paragraphs) {
		List<String> all = new ArrayList<>(List.of(paragraphs));
		all.add("Reference " + TestFiles.unique());
		byte[] content = TestFiles.docxParagraphs(all.toArray(String[]::new));
		return documentService.upload(workspaceId, new MockMultipartFile("file", filename, null, content), "Jane Doe")
				.id();
	}

	/** A fact the scripted model reports for any chunk containing its quote. */
	private record Fact(String quote, String entity, String attribute, String qualifier, String valueText,
			String valueType) {
	}

	private static final Pattern CHUNK = Pattern.compile("<chunk id=\"(\\d+)\"[^>]*>\\n?(.*?)\\n?</chunk>",
			Pattern.DOTALL);

	/** A fact-extraction reply with every scripted fact whose quote is in one of the request's chunks. */
	private static String facts(LlmRequest request, Fact... facts) {
		List<String> items = new ArrayList<>();
		Matcher chunk = CHUNK.matcher(request.userPrompt());
		while (chunk.find()) {
			for (Fact fact : facts) {
				if (chunk.group(2).contains(fact.quote())) {
					items.add("{\"chunkId\":" + chunk.group(1) + ",\"category\":\"POLICY_RULE\",\"entity\":\""
							+ fact.entity() + "\",\"attribute\":\"" + fact.attribute() + "\",\"qualifier\":\""
							+ fact.qualifier() + "\",\"valueText\":\"" + fact.valueText() + "\",\"valueType\":\""
							+ fact.valueType() + "\",\"quote\":\"" + fact.quote() + "\"}");
				}
			}
		}
		return "{\"facts\":[" + String.join(",", items) + "]}";
	}
}
