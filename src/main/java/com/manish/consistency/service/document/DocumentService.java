package com.manish.consistency.service.document;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.manish.consistency.dto.ChunkResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.dto.SupersessionResponse;
import com.manish.consistency.exception.DuplicateDocumentException;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.exception.StorageException;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.Document;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.document.FileFormat;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.model.workspace.Workspace;
import com.manish.consistency.repository.DocumentChunkRepository;
import com.manish.consistency.repository.DocumentRepository;
import com.manish.consistency.repository.FactRepository;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.storage.DocumentStorage;
import com.manish.consistency.service.storage.StoredFile;
import com.manish.consistency.service.workspace.AnalystNames;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Accepts uploads into a workspace and lists documents.
 */
@Service
public class DocumentService {

	private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

	/** Statuses whose documents no longer count as a live copy of their file. */
	private static final Set<DocumentStatus> DEAD_STATUSES = EnumSet.of(DocumentStatus.REJECTED, DocumentStatus.FAILED);

	/** Unique key on (workspace_id, active_sha256) from V1__init.sql. */
	static final String LIVE_DUPLICATE_CONSTRAINT = "uk_document_workspace_active_sha256";

	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("uploadedAt"), Sort.Order.desc("id"));

	private static final int MAX_FILENAME_LENGTH = 255;

	private final DocumentRepository documentRepository;
	private final WorkspaceService workspaceService;
	private final DocumentStorage documentStorage;
	private final AuditService auditService;
	private final DocumentChunkRepository chunkRepository;
	private final FactRepository factRepository;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;

	public DocumentService(DocumentRepository documentRepository, WorkspaceService workspaceService,
			DocumentStorage documentStorage, AuditService auditService, DocumentChunkRepository chunkRepository,
			FactRepository factRepository, ApplicationEventPublisher eventPublisher, Clock clock) {
		this.documentRepository = documentRepository;
		this.workspaceService = workspaceService;
		this.documentStorage = documentStorage;
		this.auditService = auditService;
		this.chunkRepository = chunkRepository;
		this.factRepository = factRepository;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
	}

	/**
	 * Validates, stores and records an uploaded file as a new document in status UPLOADED. Text extraction starts
	 * in the background once the upload has committed.
	 *
	 * @throws InvalidRequestException    if the analyst name is invalid or the file is empty (400)
	 * @throws ResourceNotFoundException  if the workspace does not exist (404)
	 * @throws com.manish.consistency.exception.UnsupportedFileTypeException if the extension or content is
	 *                                    not a supported format (415)
	 * @throws DuplicateDocumentException if a live document with the same content exists (409)
	 */
	@Transactional
	public DocumentResponse upload(long workspaceId, MultipartFile file, String analystName) {
		String analyst = AnalystNames.normalise(analystName);
		Workspace workspace = workspaceService.require(workspaceId);
		if (file == null || file.isEmpty()) {
			throw new InvalidRequestException("The file is empty. Choose a file to upload.");
		}
		String filename = cleanFilename(file.getOriginalFilename());
		FileFormat format = FileTypeDetector.detect(filename, readHeader(file));

		StoredFile stored;
		try (InputStream in = file.getInputStream()) {
			stored = documentStorage.store(in);
		}
		catch (IOException ex) {
			throw new StorageException("Could not read uploaded file", ex);
		}

		documentRepository.findFirstByWorkspaceIdAndSha256AndStatusNotIn(workspaceId, stored.sha256(), DEAD_STATUSES)
				.ifPresent(existing -> {
					throw new DuplicateDocumentException(existing.getId());
				});

		Document document = new Document(workspace, filename, format, stored.sha256(), stored.sizeBytes(),
				stored.storageKey(), analyst, Instant.now(clock));
		try {
			document = documentRepository.saveAndFlush(document);
		}
		catch (DataIntegrityViolationException ex) {
			// A concurrent upload of the same file passed the check above first and the unique key caught this one.
			// No queries here: the session is unusable after a failed flush.
			// Caught as DataIntegrityViolationException because that is what Spring translates the error to through
			// JPA/Hibernate; DuplicateKeyException (a subclass, from plain JDBC) is covered too.
			if (isLiveDuplicateViolation(ex)) {
				log.warn("Concurrent duplicate upload rejected by unique key {} (workspace {}, sha256 {})",
						LIVE_DUPLICATE_CONSTRAINT, workspaceId, stored.sha256());
				throw new DuplicateDocumentException();
			}
			throw ex;
		}

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("originalFilename", filename);
		payload.put("fileFormat", format.name());
		payload.put("sizeBytes", stored.sizeBytes());
		payload.put("sha256", stored.sha256());
		auditService.record(workspace, document, analyst, AuditEventType.DOCUMENT_UPLOADED, payload);
		eventPublisher.publishEvent(new DocumentUploadedEvent(document.getId()));

		log.info("Document {} uploaded ({}, {} bytes)", document.getId(), format, stored.sizeBytes());
		log.debug("Document {} original filename: {}", document.getId(), filename);
		return DocumentResponse.from(document);
	}

	/** Documents in the workspace, newest first, optionally only those with the given status. */
	@Transactional(readOnly = true)
	public List<DocumentResponse> list(long workspaceId, DocumentStatus status) {
		workspaceService.require(workspaceId);
		List<Document> documents = status == null
				? documentRepository.findByWorkspaceId(workspaceId, NEWEST_FIRST)
				: documentRepository.findByWorkspaceIdAndStatus(workspaceId, status, NEWEST_FIRST);
		return documents.stream().map(DocumentResponse::from).toList();
	}

	/** One document, or a 404. */
	@Transactional(readOnly = true)
	public DocumentResponse get(long documentId) {
		return documentRepository.findById(documentId)
				.map(DocumentResponse::from)
				.orElseThrow(() -> new ResourceNotFoundException("Document " + documentId + " was not found."));
	}

	/** The document's chunks in document order, or a 404 if the document does not exist. */
	@Transactional(readOnly = true)
	public List<ChunkResponse> listChunks(long documentId) {
		if (!documentRepository.existsById(documentId)) {
			throw new ResourceNotFoundException("Document " + documentId + " was not found.");
		}
		return chunkRepository.findByDocumentIdOrderBySeqAsc(documentId).stream().map(ChunkResponse::from).toList();
	}

	/** The document's facts in document order, or a 404 if the document does not exist. */
	@Transactional(readOnly = true)
	public List<FactResponse> listFacts(long documentId) {
		if (!documentRepository.existsById(documentId)) {
			throw new ResourceNotFoundException("Document " + documentId + " was not found.");
		}
		return factRepository.findByDocumentIdWithChunk(documentId).stream().map(FactResponse::from).toList();
	}

	/** How many facts and chunks the document has, for the page's collapsed rows (content loads on demand). */
	@Transactional(readOnly = true)
	public DocumentCounts counts(long documentId) {
		return new DocumentCounts(factRepository.countByDocumentId(documentId),
				chunkRepository.countByDocumentId(documentId));
	}

	/** The facts and chunks of a document, counted. */
	public record DocumentCounts(long facts, long chunks) {
	}

	/**
	 * The later documents that superseded some of this document's facts, oldest first, with how many each. Empty
	 * when the document is up to date.
	 */
	@Transactional(readOnly = true)
	public List<SupersessionResponse> supersededBy(long documentId) {
		return factRepository.countSupersededBy(documentId, FactStatus.SUPERSEDED).stream()
				.map(row -> new SupersessionResponse(row.getDocumentId(), row.getFilename(), row.getFacts()))
				.toList();
	}

	private static boolean isLiveDuplicateViolation(DataIntegrityViolationException ex) {
		String message = ex.getMessage();
		String causeMessage = ex.getMostSpecificCause().getMessage();
		return (message != null && message.contains(LIVE_DUPLICATE_CONSTRAINT))
				|| (causeMessage != null && causeMessage.contains(LIVE_DUPLICATE_CONSTRAINT));
	}

	private static byte[] readHeader(MultipartFile file) {
		try (InputStream in = file.getInputStream()) {
			return in.readNBytes(FileTypeDetector.HEADER_LENGTH);
		}
		catch (IOException ex) {
			throw new StorageException("Could not read uploaded file", ex);
		}
	}

	/** Strips any client-supplied path and limits the length; the name is only ever stored, never used as a path. */
	private static String cleanFilename(String original) {
		String name = original == null ? "" : original.replace('\\', '/');
		name = name.substring(name.lastIndexOf('/') + 1).strip();
		if (name.length() > MAX_FILENAME_LENGTH) {
			// Keep the extension, which the format check relies on.
			int dot = name.lastIndexOf('.');
			String extension = dot >= 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
			name = name.substring(0, MAX_FILENAME_LENGTH - extension.length()) + extension;
		}
		return name;
	}
}
