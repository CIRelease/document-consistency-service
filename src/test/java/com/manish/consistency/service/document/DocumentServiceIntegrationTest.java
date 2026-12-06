package com.manish.consistency.service.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.exception.DuplicateDocumentException;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.exception.UnsupportedFileTypeException;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.workspace.Workspace;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.WorkspaceRepository;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

@IntegrationTest
class DocumentServiceIntegrationTest {

	private static final String ANALYST = "Jane Doe";

	@Autowired
	private DocumentService documentService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private DocumentRepository documentRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private JdbcTemplate jdbc;

	private long workspaceId;

	@BeforeEach
	void setUp() {
		workspaceId = workspaceService.defaultWorkspaceId();
	}

	@Test
	void validUploadIsSavedAsUploadedWithAuditEvent() {
		DocumentResponse document = documentService.upload(workspaceId,
				file("report.pdf", TestFiles.pdf(TestFiles.unique())), "  Jane   Doe ");

		assertThat(document.status()).isEqualTo(DocumentStatus.UPLOADED);
		assertThat(document.fileFormat()).isEqualTo(FileFormat.PDF);
		assertThat(document.originalFilename()).isEqualTo("report.pdf");
		assertThat(document.uploadedBy()).isEqualTo(ANALYST);
		assertThat(document.uploadedAt()).isNotNull();
		assertThat(document.sizeBytes()).isPositive();

		// The first event is the upload; extraction (synchronous in tests) records the next one.
		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(document.id());
		assertThat(events).first().satisfies(event -> {
			assertThat(event.getEventType()).isEqualTo(AuditEventType.DOCUMENT_UPLOADED);
			assertThat(event.getActor()).isEqualTo(ANALYST);
			assertThat(event.getPayload()).contains("\"originalFilename\"", "report.pdf", "\"sha256\"");
		});
	}

	@Test
	void zipBasedFormatsAreAccepted() {
		String marker = TestFiles.unique();
		DocumentResponse docx = documentService.upload(workspaceId, file("letter.docx", TestFiles.docx(marker)),
				ANALYST);
		DocumentResponse xlsx = documentService.upload(workspaceId, file("figures.xlsx", TestFiles.xlsx(marker)),
				ANALYST);

		assertThat(docx.fileFormat()).isEqualTo(FileFormat.DOCX);
		assertThat(xlsx.fileFormat()).isEqualTo(FileFormat.XLSX);
	}

	@Test
	void duplicateLiveUploadIsConflictNamingExistingDocument() {
		byte[] content = TestFiles.pdf(TestFiles.unique());
		DocumentResponse first = documentService.upload(workspaceId, file("a.pdf", content), ANALYST);

		assertThatThrownBy(() -> documentService.upload(workspaceId, file("copy-of-a.pdf", content), ANALYST))
				.isInstanceOfSatisfying(DuplicateDocumentException.class, ex -> {
					assertThat(ex.getExistingDocumentId()).isEqualTo(first.id());
					assertThat(ex.getMessage()).contains("document " + first.id());
				});
	}

	@Test
	void reUploadIsAllowedAfterTheFirstIsRejected() {
		byte[] content = TestFiles.pdf(TestFiles.unique());
		DocumentResponse first = documentService.upload(workspaceId, file("a.pdf", content), ANALYST);
		jdbc.update("UPDATE document SET status = 'REJECTED' WHERE id = ?", first.id());

		DocumentResponse second = documentService.upload(workspaceId, file("a.pdf", content), ANALYST);

		assertThat(second.id()).isNotEqualTo(first.id());
		assertThat(second.status()).isEqualTo(DocumentStatus.UPLOADED);
	}

	@Test
	void wrongExtensionIsUnsupported() {
		assertThatThrownBy(() -> documentService.upload(workspaceId,
				file("notes.txt", TestFiles.pdf(TestFiles.unique())), ANALYST))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}

	@Test
	void rightExtensionWithWrongMagicBytesIsUnsupported() {
		assertThatThrownBy(() -> documentService.upload(workspaceId,
				file("report.pdf", TestFiles.zip(TestFiles.unique())), ANALYST))
				.isInstanceOf(UnsupportedFileTypeException.class);
		assertThatThrownBy(() -> documentService.upload(workspaceId,
				file("figures.xlsx", "not a zip".getBytes()), ANALYST))
				.isInstanceOf(UnsupportedFileTypeException.class);
	}

	@Test
	void emptyFileIsInvalid() {
		assertThatThrownBy(() -> documentService.upload(workspaceId, file("empty.pdf", new byte[0]), ANALYST))
				.isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void unknownWorkspaceIsNotFound() {
		assertThatThrownBy(() -> documentService.upload(999_999L,
				file("report.pdf", TestFiles.pdf(TestFiles.unique())), ANALYST))
				.isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void invalidAnalystNameIsInvalid() {
		assertThatThrownBy(() -> documentService.upload(workspaceId,
				file("report.pdf", TestFiles.pdf(TestFiles.unique())), " J "))
				.isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void clientSuppliedPathIsStrippedFromFilename() {
		DocumentResponse document = documentService.upload(workspaceId,
				file("..\\..\\secret\\report.pdf", TestFiles.pdf(TestFiles.unique())), ANALYST);

		assertThat(document.originalFilename()).isEqualTo("report.pdf");
	}

	/**
	 * Pins the behaviour the race handling in {@link DocumentService#upload} relies on: through JPA, MySQL's
	 * duplicate-key error on the live-copy unique key arrives as a {@link DataIntegrityViolationException}
	 * (not the {@code DuplicateKeyException} subclass) whose message names the key.
	 */
	@Test
	void liveDuplicateViolationArrivesAsDataIntegrityViolationNamingTheConstraint() {
		Workspace workspace = workspaceRepository.findById(workspaceId).orElseThrow();
		String sha = TestFiles.unique().replace("-", "").repeat(2);
		documentRepository.saveAndFlush(newDocument(workspace, sha));

		assertThatThrownBy(() -> documentRepository.saveAndFlush(newDocument(workspace, sha)))
				.isInstanceOf(DataIntegrityViolationException.class)
				.hasMessageContaining(DocumentService.LIVE_DUPLICATE_CONSTRAINT);
	}

	private static Document newDocument(Workspace workspace, String sha) {
		return new Document(workspace, "direct.pdf", FileFormat.PDF, sha, 1, sha, ANALYST, Instant.now());
	}

	private static MockMultipartFile file(String filename, byte[] content) {
		return new MockMultipartFile("file", filename, "application/octet-stream", content);
	}
}
