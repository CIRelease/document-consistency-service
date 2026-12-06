package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.controller.web.AnalystSessionTestSupport;
import com.manish.consistency.dto.ChunkResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.LocationType;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.service.document.DocumentService;
import com.manish.consistency.service.document.TestFiles;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Upload → background extraction (synchronous in tests) → chunks, status and audit events.
 */
@IntegrationTest
class TextExtractionIntegrationTest {

	@Autowired
	private DocumentService documentService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private MockMvcTester mvc;

	private long workspaceId;

	@BeforeEach
	void setUp() {
		workspaceId = workspaceService.defaultWorkspaceId();
	}

	@Test
	void pdfUploadIsExtractedIntoPageChunks() {
		String marker = TestFiles.unique();
		long id = upload("report.pdf", TestFiles.pdfPages("First page " + marker + ".", "Second page."));

		List<ChunkResponse> chunks = documentService.listChunks(id);
		assertThat(chunks).extracting(ChunkResponse::seq).containsExactly(0, 1);
		assertThat(chunks).extracting(ChunkResponse::locationLabel).containsExactly("Page 1", "Page 2");
		assertThat(chunks).extracting(ChunkResponse::locationType).containsOnly(LocationType.PAGE);
		assertThat(chunks.get(0).text()).contains(marker);

		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(id);
		assertThat(events).extracting(AuditEvent::getEventType)
				.containsExactly(AuditEventType.DOCUMENT_UPLOADED, AuditEventType.DOCUMENT_EXTRACTED,
						AuditEventType.FACTS_EXTRACTED, AuditEventType.CONFLICTS_DETECTED);
		assertThat(events.get(1).getActor()).isEqualTo(TextExtractionService.SYSTEM_ACTOR);
		assertThat(events.get(1).getPayload()).contains("\"chunkCount\"");
	}

	@Test
	void docxAndXlsxUploadsAreExtracted() {
		String marker = TestFiles.unique();
		long docx = upload("letter.docx", TestFiles.docx(marker));
		long xlsx = upload("figures.xlsx", TestFiles.xlsx(marker));

		assertThat(documentService.listChunks(docx)).singleElement().satisfies(chunk -> {
			assertThat(chunk.locationType()).isEqualTo(LocationType.PARAGRAPH);
			assertThat(chunk.locationLabel()).isEqualTo("¶1");
			assertThat(chunk.text()).contains(marker);
		});
		assertThat(documentService.listChunks(xlsx)).extracting(ChunkResponse::text)
				.containsExactly("Name | Value", "Name: " + marker + " | Value: 42");
		assertThat(documentService.get(docx).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(documentService.get(xlsx).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
	}

	@Test
	void corruptFileFailsWithReasonAndAuditEvent() {
		long id = upload("broken.pdf", ("%PDF-1.4\nnot really a PDF " + TestFiles.unique())
				.getBytes(StandardCharsets.US_ASCII));

		DocumentResponse document = documentService.get(id);
		assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
		assertThat(document.failureReason()).isEqualTo("The file is corrupt or could not be read.");
		assertThat(documentService.listChunks(id)).isEmpty();
		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(id);
		assertThat(events).extracting(AuditEvent::getEventType)
				.containsExactly(AuditEventType.DOCUMENT_UPLOADED, AuditEventType.DOCUMENT_FAILED);
		assertThat(events.get(1).getActor()).isEqualTo(TextExtractionService.SYSTEM_ACTOR);
	}

	@Test
	void documentWithoutTextFails() {
		// A blank page plus a marker in the metadata only, so the content is unique but has no text.
		long id = upload("scan.pdf", TestFiles.pdfPages(""), TestFiles.unique());

		DocumentResponse document = documentService.get(id);
		assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
		assertThat(document.failureReason()).isEqualTo(TextExtractionService.NO_TEXT);
	}

	@Test
	void failedDocumentCanBeUploadedAgain() {
		byte[] corrupt = ("%PDF-1.4\nbroken " + TestFiles.unique()).getBytes(StandardCharsets.US_ASCII);
		long first = upload("broken.pdf", corrupt);

		long second = upload("broken.pdf", corrupt);

		assertThat(second).isNotEqualTo(first);
	}

	@Test
	void chunksAreAvailableOverRest() {
		long id = upload("api.pdf", TestFiles.pdf(TestFiles.unique()));

		assertThat(mvc.get().uri("/api/v1/documents/{id}/chunks", id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].locationLabel", v -> v.assertThat().isEqualTo("Page 1"))
				.hasPathSatisfying("$[0].locationType", v -> v.assertThat().isEqualTo("PAGE"));
		assertThat(mvc.get().uri("/api/v1/documents/{id}/chunks", 999_999)).hasStatus(404);
	}

	@Test
	void documentPageListsChunksWithLocations() {
		String marker = TestFiles.unique();
		long id = upload("page.docx", TestFiles.docx(marker));

		assertThat(mvc.get().uri("/documents/{id}", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("page.docx", "Show extracted text (1 chunk)")
				.doesNotContain(marker);
		assertThat(mvc.get().uri("/documents/{id}/chunks", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("¶1")
				.contains(marker);
		assertThat(mvc.get().uri("/").session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.bodyText()
				.contains("href=\"/documents/" + id + "\"");
	}

	private long upload(String filename, byte[] content) {
		return documentService.upload(workspaceId, new MockMultipartFile("file", filename, null, content), "Jane Doe")
				.id();
	}

	/** Uploads content that differs from earlier uploads only by an appended PDF comment. */
	private long upload(String filename, byte[] pdf, String marker) {
		byte[] withComment = (new String(pdf, StandardCharsets.ISO_8859_1) + "\n% " + marker + "\n")
				.getBytes(StandardCharsets.ISO_8859_1);
		return upload(filename, withComment);
	}
}
