package com.manish.consistency.controller.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.service.document.TestFiles;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@IntegrationTest
class DocumentApiIntegrationTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private WorkspaceService workspaceService;

	private long workspaceId;

	@BeforeEach
	void setUp() {
		workspaceId = workspaceService.defaultWorkspaceId();
	}

	@Test
	void uploadWithoutAnalystHeaderIsBadRequestProblem() {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId)
				.multipart().file(pdf()))
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.detail", v -> v.assertThat().asString().contains("X-Analyst-Name"));
	}

	@Test
	void uploadWithInvalidAnalystHeaderIsBadRequestProblem() {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId)
				.multipart().file(pdf())
				.header(DocumentController.ANALYST_HEADER, "J"))
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
	}

	@Test
	void successfulUploadIsAcceptedWithLocation() {
		MvcTestResult result = mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId)
				.multipart().file(pdf())
				.header(DocumentController.ANALYST_HEADER, "Jane Doe")
				.exchange();

		assertThat(result).hasStatus(202)
				.bodyJson()
				.hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("UPLOADED"))
				.hasPathSatisfying("$.uploadedBy", v -> v.assertThat().isEqualTo("Jane Doe"));
		String location = result.getResponse().getHeader(HttpHeaders.LOCATION);
		assertThat(location).matches(".*/api/v1/documents/\\d+$");

		assertThat(mvc.get().uri(location)).hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$.originalFilename", v -> v.assertThat().isEqualTo("report.pdf"));
	}

	@Test
	void duplicateUploadIsConflictWithExistingId() {
		MockMultipartFile file = pdf();
		mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId).multipart().file(file)
				.header(DocumentController.ANALYST_HEADER, "Jane Doe").exchange();

		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId).multipart().file(file)
				.header(DocumentController.ANALYST_HEADER, "Jane Doe"))
				.hasStatus(409)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.existingDocumentId", v -> v.assertThat().isNotNull());
	}

	@Test
	void unknownDocumentIsNotFoundProblem() {
		assertThat(mvc.get().uri("/api/v1/documents/{id}", 999_999))
				.hasStatus(404)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
	}

	@Test
	void listsDocumentsAndAuditEvents() {
		mvc.post().uri("/api/v1/workspaces/{id}/documents", workspaceId).multipart().file(pdf())
				.header(DocumentController.ANALYST_HEADER, "Audit Tester").exchange();

		// Processing runs synchronously in tests, so the document is already REVIEW_REQUIRED and the newest events
		// are conflict detection, fact extraction and text extraction (by "system") and, before them, the upload
		// (by the analyst).
		assertThat(mvc.get().uri("/api/v1/workspaces/{id}/documents?status=REVIEW_REQUIRED", workspaceId))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].status", v -> v.assertThat().isEqualTo("REVIEW_REQUIRED"));
		assertThat(mvc.get().uri("/api/v1/workspaces/{id}/audit-events", workspaceId))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].eventType", v -> v.assertThat().isEqualTo("CONFLICTS_DETECTED"))
				.hasPathSatisfying("$[0].actor", v -> v.assertThat().isEqualTo("system"))
				.hasPathSatisfying("$[1].eventType", v -> v.assertThat().isEqualTo("FACTS_EXTRACTED"))
				.hasPathSatisfying("$[1].actor", v -> v.assertThat().isEqualTo("system"))
				.hasPathSatisfying("$[2].eventType", v -> v.assertThat().isEqualTo("DOCUMENT_EXTRACTED"))
				.hasPathSatisfying("$[2].actor", v -> v.assertThat().isEqualTo("system"))
				.hasPathSatisfying("$[3].eventType", v -> v.assertThat().isEqualTo("DOCUMENT_UPLOADED"))
				.hasPathSatisfying("$[3].actor", v -> v.assertThat().isEqualTo("Audit Tester"));
	}

	@Test
	void unknownStatusFilterIsBadRequest() {
		assertThat(mvc.get().uri("/api/v1/workspaces/{id}/documents?status=NOPE", workspaceId))
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
	}

	private static MockMultipartFile pdf() {
		return new MockMultipartFile("file", "report.pdf", "application/pdf", TestFiles.pdf(TestFiles.unique()));
	}
}
