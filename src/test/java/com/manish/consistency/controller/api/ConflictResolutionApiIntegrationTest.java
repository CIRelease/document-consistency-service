package com.manish.consistency.controller.api;

import static com.manish.consistency.service.document.ReviewScenario.ANALYST;
import static org.assertj.core.api.Assertions.assertThat;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.service.conflict.ConflictService;
import com.manish.consistency.service.document.DocumentDecisionService;
import com.manish.consistency.service.document.DocumentService;
import com.manish.consistency.service.document.ReviewScenario;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * The review API: resolving a conflict, accepting and rejecting a document. Status codes and ProblemDetail bodies.
 * Covers {@link ConflictController} and the decision endpoints of {@link DocumentController}.
 */
@IntegrationTest
class ConflictResolutionApiIntegrationTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private DocumentService documentService;

	@Autowired
	private DocumentDecisionService decisionService;

	@Autowired
	private ConflictService conflictService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private FakeLlmClient llm;

	private ReviewScenario scenario;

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
	void resolveAcceptAndReadBack() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		long kept = scenario.factId(id, "£30");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT);

		assertThat(post("/api/v1/documents/{id}/accept", null, id))
				.hasStatus(409)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Invalid state"))
				.hasPathSatisfying("$.detail", v -> v.assertThat().asString().contains("1 conflict is still open"));

		assertThat(post("/api/v1/conflicts/{id}/resolution",
				"{\"resolution\":\"KEEP_THIS\",\"factId\":" + kept + ",\"note\":\"Appendix is authoritative.\"}",
				conflict.id()))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("RESOLVED"))
				.hasPathSatisfying("$.resolution", v -> v.assertThat().isEqualTo("KEEP_THIS"))
				.hasPathSatisfying("$.resolutionFactId", v -> v.assertThat().isEqualTo((int) kept))
				.hasPathSatisfying("$.resolvedBy", v -> v.assertThat().isEqualTo(ANALYST));

		assertThat(mvc.get().uri("/api/v1/documents/{id}/conflicts", id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].resolution", v -> v.assertThat().isEqualTo("KEEP_THIS"))
				.hasPathSatisfying("$[0].note", v -> v.assertThat().isEqualTo("Appendix is authoritative."))
				.hasPathSatisfying("$[0].resolvedBy", v -> v.assertThat().isEqualTo(ANALYST))
				.hasPathSatisfying("$[0].resolvedAt", v -> v.assertThat().isNotNull());

		assertThat(post("/api/v1/documents/{id}/accept", null, id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("ACCEPTED"))
				.hasPathSatisfying("$.decidedBy", v -> v.assertThat().isEqualTo(ANALYST));

		assertThat(post("/api/v1/conflicts/{id}/resolution", "{\"resolution\":\"BOTH_VALID\"}", conflict.id()))
				.hasStatus(409)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Invalid state"));
		assertThat(post("/api/v1/documents/{id}/reject", "{\"reason\":\"Too late.\"}", id)).hasStatus(409);
	}

	@Test
	void invalidResolutionsAreBadRequests() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		long conflictId = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT).id();

		assertBadRequest(post("/api/v1/conflicts/{id}/resolution", "{\"resolution\":\"KEEP_NEW\"}", conflictId),
				"Invalid request", "KEEP_NEW cannot be used for a conflict within the document.");
		assertBadRequest(post("/api/v1/conflicts/{id}/resolution", "{\"resolution\":\"KEEP_THIS\"}", conflictId),
				"Invalid request", "KEEP_THIS needs the factId of the fact to keep.");
		assertBadRequest(post("/api/v1/conflicts/{id}/resolution",
				"{\"resolution\":\"KEEP_THIS\",\"factId\":999999}", conflictId),
				"Invalid request", "Fact 999999 is not one of the two facts of this conflict.");
		assertThat(post("/api/v1/conflicts/{id}/resolution",
				"{\"resolution\":\"NOT_A_CONFLICT\",\"note\":\"" + "x".repeat(501) + "\"}", conflictId))
				.hasStatus(400)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Validation failed"))
				.hasPathSatisfying("$.errors[0].field", v -> v.assertThat().isEqualTo("note"));
		assertThat(post("/api/v1/conflicts/{id}/resolution", "{\"resolution\":\"MAYBE\"}", conflictId))
				.hasStatus(400);
		assertThat(post("/api/v1/conflicts/{id}/resolution", "{}", conflictId))
				.hasStatus(400)
				.bodyJson()
				.hasPathSatisfying("$.errors[0].field", v -> v.assertThat().isEqualTo("resolution"));
		assertThat(mvc.post().uri("/api/v1/conflicts/{id}/resolution", conflictId)
				.contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"BOTH_VALID\"}"))
				.as("missing analyst header")
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
	}

	@Test
	void unknownConflictsAndDocumentsAreNotFound() {
		assertThat(post("/api/v1/conflicts/{id}/resolution", "{\"resolution\":\"BOTH_VALID\"}", 999_999))
				.hasStatus(404)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(post("/api/v1/documents/{id}/accept", null, 999_999)).hasStatus(404);
		assertThat(post("/api/v1/documents/{id}/reject", "{\"reason\":\"No.\"}", 999_999)).hasStatus(404);
	}

	@Test
	void rejectNeedsAReason() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThat(post("/api/v1/documents/{id}/reject", "{\"reason\":\"   \"}", id))
				.hasStatus(400)
				.bodyJson()
				.hasPathSatisfying("$.errors[0].field", v -> v.assertThat().isEqualTo("reason"));
		assertThat(post("/api/v1/documents/{id}/reject", "{\"reason\":\"" + "x".repeat(501) + "\"}", id))
				.hasStatus(400);
		assertThat(post("/api/v1/documents/{id}/reject", "{\"reason\":\"Wrong version uploaded.\"}", id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("REJECTED"))
				.hasPathSatisfying("$.rejectReason", v -> v.assertThat().isEqualTo("Wrong version uploaded."));
	}

	private MvcTestResult post(String uri, String json, Object id) {
		var request = mvc.post().uri(uri, id).header(DocumentController.ANALYST_HEADER, ANALYST);
		if (json != null) {
			request = request.contentType(MediaType.APPLICATION_JSON).content(json);
		}
		return request.exchange();
	}

	private static void assertBadRequest(MvcTestResult result, String title, String detail) {
		assertThat(result)
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo(title))
				.hasPathSatisfying("$.detail", v -> v.assertThat().isEqualTo(detail));
	}
}
