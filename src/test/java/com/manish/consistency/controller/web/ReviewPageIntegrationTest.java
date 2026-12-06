package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.service.conflict.ConflictResolutionService;
import com.manish.consistency.service.conflict.ConflictService;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * The document page by status, the review forms (POST-redirect-GET), the fragments loaded on demand, the
 * superseded note and the documents list.
 */
@IntegrationTest
class ReviewPageIntegrationTest {

	private static final String ANALYST = "Page Tester";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private DocumentService documentService;

	@Autowired
	private DocumentDecisionService decisionService;

	@Autowired
	private ConflictService conflictService;

	@Autowired
	private ConflictResolutionService resolutionService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private FakeLlmClient llm;

	@Autowired
	private JdbcTemplate jdbc;

	private ReviewScenario scenario;
	private final MockHttpSession session = AnalystSessionTestSupport.signedIn(ANALYST);

	@BeforeEach
	void setUp() {
		llm.reset();
		scenario = new ReviewScenario(documentService, decisionService, conflictService, llm,
				workspaceService.defaultWorkspaceId());
	}

	@AfterEach
	void tearDown() {
		llm.reset();
	}

	@Test
	void aDocumentBeingProcessedShowsOnlyALiveStatusLine() {
		long id = scenario.upload("processing.docx", scenario.subject(), "£35");
		jdbc.update("UPDATE document SET status = 'PROCESSING' WHERE id = ?", id);
		try {
			assertThat(mvc.get().uri("/documents/{id}", id).session(session))
					.hasStatusOk()
					.bodyText()
					.contains("Processing this document", "data-poll-status", "data-status=\"PROCESSING\"",
							"data-status-url=\"/documents/" + id + "/status\"")
					.doesNotContain("Accept document", "details-rows", "Show 1 extracted fact");
			assertThat(mvc.get().uri("/documents/{id}/status", id).session(session))
					.hasStatusOk()
					.hasContentTypeCompatibleWith(MediaType.TEXT_PLAIN)
					.hasBodyTextEqualTo("PROCESSING");
			assertThat(mvc.get().uri("/").session(session))
					.bodyText()
					.contains("data-status-url=\"/documents/" + id + "/status\"");
		}
		finally {
			jdbc.update("UPDATE document SET status = 'REVIEW_REQUIRED' WHERE id = ?", id);
		}
	}

	@Test
	void reviewShowsTheDecisionBarAndAcceptIsDisabledWhileConflictsAreOpen() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.hasStatusOk()
				.bodyText()
				.contains("<button type=\"submit\" disabled=\"disabled\">Accept document</button>",
						"1 conflict still open. Resolve them to accept.", "Reject…", "name=\"reason\"",
						"Within this document (1)", "Keep this", "Both valid", "Not a conflict")
				.doesNotContain("Against the repository (", "Keep new (replaces existing)");
	}

	@Test
	void unjudgedPairsAreCountedApartInTheDecisionBar() {
		scenario.judgeWith(request -> {
			throw new LlmCallException("LLM call failed with HTTP status 529");
		});
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("1 conflict still open (1 not assessed by the judge)", "not assessed by the judge");
	}

	@Test
	void resolvingThroughTheFormCollapsesTheCardAndEnablesAccept() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		long kept = scenario.factId(id, "£30");
		long conflictId = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT).id();

		assertThat(mvc.post().uri("/conflicts/{id}/resolution", conflictId).session(session)
				.param("decision", "KEEP_THIS:" + kept).param("note", "Appendix wins.")
				.param("documentId", String.valueOf(id)))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/documents/" + id)
				.flash().containsEntry("successMessage", "Conflict resolved.");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("Kept £30 (¶2)", ANALYST, "Note: Appendix wins.",
						"href=\"/documents/" + id + "?change=" + conflictId + "#conflict-" + conflictId + "\"",
						"<button type=\"submit\">Accept document</button>")
				.doesNotContain("Keep this", "still open");

		assertThat(mvc.get().uri("/documents/{id}", id).param("change", String.valueOf(conflictId)).session(session))
				.bodyText()
				.contains("Keep this", "Currently: Kept £30 (¶2)", "Appendix wins.");
	}

	@Test
	void aFormErrorComesBackAsAMessage() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		long conflictId = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT).id();

		assertThat(mvc.post().uri("/conflicts/{id}/resolution", conflictId).session(session)
				.param("decision", "KEEP_NEW").param("documentId", String.valueOf(id)))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/documents/" + id)
				.flash().containsEntry("errorMessage", "KEEP_NEW cannot be used for a conflict within the document.");
		assertThat(mvc.post().uri("/documents/{id}/accept", id).session(session))
				.hasStatus3xxRedirection()
				.flash().containsEntry("errorMessage", "1 conflict is still open. Resolve them before accepting.");
	}

	@Test
	void acceptingThroughTheFormShowsTheDecisionAndTheResolutions() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		resolutionService.resolve(scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT).id(),
				new ResolutionRequest(ConflictResolution.BOTH_VALID, null, null), ANALYST);

		assertThat(mvc.post().uri("/documents/{id}/accept", id).session(session))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/documents/" + id)
				.flash().containsEntry("successMessage", "Document accepted.");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("<strong>Accepted</strong>", "by <span>" + ANALYST + "</span>", "Resolutions (1)", "Both valid")
				.doesNotContain("Accept document", "Reject…", "?change=");
	}

	@Test
	void rejectingThroughTheFormNeedsAReasonAndShowsIt() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThat(mvc.post().uri("/documents/{id}/reject", id).session(session).param("reason", "  "))
				.hasStatus3xxRedirection()
				.flash().containsEntry("errorMessage", "Give a reason of 1 to 500 characters.");
		assertThat(mvc.post().uri("/documents/{id}/reject", id).session(session)
				.param("reason", "Draft uploaded by mistake."))
				.hasStatus3xxRedirection()
				.flash().containsEntry("successMessage", "Document rejected.");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("<strong>Rejected</strong>", "Draft uploaded by mistake.", "Resolutions (0)")
				.doesNotContain("Accept document");
	}

	@Test
	void factsChunksAndDismissedPairsLoadFromFragmentsNotWithThePage() {
		Subject subject = scenario.subject();
		long id = scenario.upload("single.docx", subject, "£35");
		String quote = subject.quote("£35");

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("No conflicts found", "Show 1 extracted fact", "Show extracted text (2 chunks)",
						"data-src=\"/documents/" + id + "/facts\"", "data-src=\"/documents/" + id + "/chunks\"")
				.doesNotContain(quote, "pairs dismissed automatically");
		assertThat(mvc.get().uri("/documents/{id}/facts", id).session(session))
				.hasStatusOk()
				.bodyText()
				.contains("From the text", quote, "£35", "35 GBP", "Pending")
				.doesNotContain("<html");
		assertThat(mvc.get().uri("/documents/{id}/chunks", id).session(session))
				.hasStatusOk()
				.bodyText()
				.contains("¶1", quote);
		assertThat(mvc.get().uri("/documents/{id}/dismissed", id).session(session))
				.hasStatusOk()
				.bodyText()
				.contains("No pairs were dismissed automatically.");
	}

	@Test
	void spreadsheetFactsAreGroupedBySheet() {
		String marker = TestFiles.unique();
		long id = documentService.upload(workspaceService.defaultWorkspaceId(),
				new MockMultipartFile("file", "figures.xlsx", null, TestFiles.xlsx(marker)), ANALYST).id();

		assertThat(mvc.get().uri("/documents/{id}/facts", id).session(session))
				.bodyText()
				.contains("Sheet: Data (1 fact)", marker)
				.doesNotContain("From the text");
	}

	@Test
	void anAcceptedDocumentWithSupersededFactsSaysItIsOutOfDate() {
		Subject subject = scenario.subject();
		long old = scenario.uploadAccepted("rates-2025.docx", subject, "£30");
		long newer = scenario.upload("rates-2026.docx", subject, "£35");

		// The open card names the accepted document, links to it and shows when it was accepted.
		assertThat(mvc.get().uri("/documents/{id}", newer).session(session))
				.bodyText()
				.contains("Against the repository (1)", "<a href=\"/documents/" + old + "\">rates-2025.docx</a>",
						"<span class=\"hint\">accepted ", "Keep new (replaces existing)", "Keep existing");

		resolutionService.resolve(scenario.onlyConflict(newer, ConflictScope.CROSS_DOCUMENT).id(),
				new ResolutionRequest(ConflictResolution.KEEP_NEW, null, null), ANALYST);
		assertThat(mvc.get().uri("/documents/{id}", newer).session(session))
				.bodyText()
				.contains("Kept the new fact (replaces the existing one)", "rates-2025.docx");

		decisionService.accept(newer, ANALYST);

		assertThat(mvc.get().uri("/documents/{id}", old).session(session))
				.bodyText()
				.contains("1 fact superseded by", "href=\"/documents/" + newer + "\"", "rates-2026.docx",
						"This document is out of date.");
		assertThat(mvc.get().uri("/documents/{id}", newer).session(session))
				.bodyText()
				.doesNotContain("out of date");
	}

	@Test
	void theListShowsOpenConflictsPerDocument() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThat(mvc.get().uri("/").session(session))
				.bodyText()
				.contains("<th>Open conflicts</th>")
				.containsPattern("href=\"/documents/" + id + "\">handbook.docx</a>[\\s\\S]*?"
						+ "<td class=\"num open-conflicts\">1</td>");
	}

	@Test
	void aFailedDocumentShowsItsReason() {
		long id = documentService.upload(workspaceService.defaultWorkspaceId(), new MockMultipartFile("file",
				"broken.pdf", null, ("%PDF-1.4\nnot really a PDF " + TestFiles.unique())
						.getBytes(StandardCharsets.US_ASCII)), ANALYST).id();

		assertThat(mvc.get().uri("/documents/{id}", id).session(session))
				.bodyText()
				.contains("FAILED", documentService.get(id).failureReason())
				.doesNotContain("Accept document");
	}
}
