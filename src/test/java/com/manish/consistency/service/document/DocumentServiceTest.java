package com.manish.consistency.service.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import com.manish.consistency.exception.DuplicateDocumentException;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.workspace.Workspace;
import com.manish.consistency.repository.DocumentChunkRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.storage.DocumentStorage;
import com.manish.consistency.service.storage.StoredFile;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Unit tests for the paths of {@link DocumentService} that cannot be reproduced reliably against the database.
 */
class DocumentServiceTest {

	private static final String SHA = "a".repeat(64);

	private DocumentRepository documentRepository;
	private AuditService auditService;
	private DocumentService service;

	@BeforeEach
	void setUp() {
		documentRepository = mock(DocumentRepository.class);
		WorkspaceService workspaceService = mock(WorkspaceService.class);
		DocumentStorage storage = mock(DocumentStorage.class);
		auditService = mock(AuditService.class);
		when(workspaceService.require(anyLong())).thenReturn(mock(Workspace.class));
		when(storage.store(any())).thenReturn(new StoredFile(SHA, SHA, 42));
		when(documentRepository.findFirstByWorkspaceIdAndSha256AndStatusNotIn(anyLong(), anyString(), anyCollection()))
				.thenReturn(Optional.empty());
		Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);
		service = new DocumentService(documentRepository, workspaceService, storage, auditService,
				mock(DocumentChunkRepository.class), mock(FactRepository.class), mock(ApplicationEventPublisher.class),
				clock);
	}

	@Test
	void concurrentDuplicateCaughtByUniqueKeyIsReportedAsDuplicate() {
		when(documentRepository.saveAndFlush(any(Document.class))).thenThrow(new DuplicateKeyException(
				"Duplicate entry '1-" + SHA + "' for key 'document." + DocumentService.LIVE_DUPLICATE_CONSTRAINT + "'"));

		assertThatThrownBy(() -> service.upload(1L, pdf(), "Jane Doe"))
				.isInstanceOfSatisfying(DuplicateDocumentException.class, ex -> {
					assertThat(ex.getExistingDocumentId()).isNull();
					assertThat(ex.getMessage()).isEqualTo("This file has already been uploaded.");
				});
		verify(auditService, never()).record(any(), any(), any(), any(), any());
	}

	@Test
	void concurrentDuplicateAsTranslatedByHibernateIsReportedAsDuplicate() {
		// The shape Spring produces through JPA/Hibernate (see DocumentServiceIntegrationTest).
		when(documentRepository.saveAndFlush(any(Document.class))).thenThrow(new DataIntegrityViolationException(
				"could not execute statement [Duplicate entry '1-" + SHA + "' for key 'document."
						+ DocumentService.LIVE_DUPLICATE_CONSTRAINT + "']; constraint [document."
						+ DocumentService.LIVE_DUPLICATE_CONSTRAINT + "]"));

		assertThatThrownBy(() -> service.upload(1L, pdf(), "Jane Doe"))
				.isInstanceOfSatisfying(DuplicateDocumentException.class,
						ex -> assertThat(ex.getExistingDocumentId()).isNull());
	}

	@Test
	void otherIntegrityViolationsAreRethrown() {
		DataIntegrityViolationException other = new DataIntegrityViolationException(
				"Check constraint 'ck_document_status' is violated.");
		when(documentRepository.saveAndFlush(any(Document.class))).thenThrow(other);

		assertThatThrownBy(() -> service.upload(1L, pdf(), "Jane Doe")).isSameAs(other);
	}

	@Test
	void otherDuplicateKeyViolationsAreRethrown() {
		DuplicateKeyException other = new DuplicateKeyException("Duplicate entry for key 'document.some_other_key'");
		when(documentRepository.saveAndFlush(any(Document.class))).thenThrow(other);

		assertThatThrownBy(() -> service.upload(1L, pdf(), "Jane Doe")).isSameAs(other);
	}

	private static MockMultipartFile pdf() {
		return new MockMultipartFile("file", "report.pdf", "application/pdf", TestFiles.pdf(TestFiles.unique()));
	}
}
