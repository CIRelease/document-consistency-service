package com.manish.consistency.controller.api;

import java.net.URI;
import java.util.List;

import com.manish.consistency.dto.ChunkResponse;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.service.conflict.ConflictService;
import com.manish.consistency.service.document.DocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Upload and read documents.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Documents", description = "Upload documents and read their status")
public class DocumentController {

	public static final String ANALYST_HEADER = "X-Analyst-Name";

	private final DocumentService documentService;
	private final ConflictService conflictService;

	public DocumentController(DocumentService documentService, ConflictService conflictService) {
		this.documentService = documentService;
		this.conflictService = conflictService;
	}

	@PostMapping(path = "/workspaces/{workspaceId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Operation(summary = "Upload a document",
			description = "Accepts a PDF, DOCX or XLSX file. The document is stored in status UPLOADED; processing "
					+ "will be asynchronous, so the response is 202 Accepted with a Location header.")
	@ApiResponse(responseCode = "202", description = "Document accepted for processing")
	@ApiResponse(responseCode = "400", description = "Missing or invalid analyst name, or an empty file",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Workspace not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The same file is already a live document in the workspace",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "413", description = "The file is larger than the upload limit",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "415", description = "Not a PDF, DOCX or XLSX file (extension or content)",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<DocumentResponse> upload(
			@PathVariable long workspaceId,
			@RequestPart("file") MultipartFile file,
			@Parameter(in = ParameterIn.HEADER, required = true,
					description = "Name of the analyst making the change (identification only), 2 to 60 characters")
			@RequestHeader(ANALYST_HEADER) String analystName) {
		DocumentResponse document = documentService.upload(workspaceId, file, analystName);
		URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
				.path("/api/v1/documents/{id}").buildAndExpand(document.id()).toUri();
		return ResponseEntity.accepted().location(location).body(document);
	}

	@GetMapping("/workspaces/{workspaceId}/documents")
	@Operation(summary = "List documents", description = "Newest first, optionally filtered by status.")
	@ApiResponse(responseCode = "200", description = "The documents")
	@ApiResponse(responseCode = "400", description = "Unknown status value",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Workspace not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public List<DocumentResponse> list(@PathVariable long workspaceId,
			@RequestParam(name = "status", required = false) DocumentStatus status) {
		return documentService.list(workspaceId, status);
	}

	@GetMapping("/documents/{documentId}")
	@Operation(summary = "Get a document")
	@ApiResponse(responseCode = "200", description = "The document")
	@ApiResponse(responseCode = "404", description = "Document not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public DocumentResponse get(@PathVariable long documentId) {
		return documentService.get(documentId);
	}

	@GetMapping("/documents/{documentId}/chunks")
	@Operation(summary = "List a document's text chunks",
			description = "Chunks in document order, each with its location (page, paragraph, table row or sheet "
					+ "cells). Empty until text extraction has finished.")
	@ApiResponse(responseCode = "200", description = "The chunks")
	@ApiResponse(responseCode = "404", description = "Document not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public List<ChunkResponse> chunks(@PathVariable long documentId) {
		return documentService.listChunks(documentId);
	}

	@GetMapping("/documents/{documentId}/facts")
	@Operation(summary = "List a document's facts",
			description = "Facts in document order, each with its location, its exact quote, the value as written and "
					+ "its normalised form. Empty until fact extraction has finished.")
	@ApiResponse(responseCode = "200", description = "The facts")
	@ApiResponse(responseCode = "404", description = "Document not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public List<FactResponse> facts(@PathVariable long documentId) {
		return documentService.listFacts(documentId);
	}

	@GetMapping("/documents/{documentId}/conflicts")
	@Operation(summary = "List a document's conflicts",
			description = "Pairs of facts that may disagree: a fact of this document against a current fact of "
					+ "another document (CROSS_DOCUMENT) or against another fact of this document (WITHIN_DOCUMENT). "
					+ "Each has both facts with their quotes and locations, the judge's proposed category, its "
					+ "confidence (the model's own estimate, not a calibrated probability) and a one-sentence "
					+ "rationale. Open conflicts come first. Empty until conflict detection has finished.")
	@ApiResponse(responseCode = "200", description = "The conflicts")
	@ApiResponse(responseCode = "404", description = "Document not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public List<ConflictResponse> conflicts(@PathVariable long documentId) {
		return conflictService.listForDocument(documentId);
	}
}
