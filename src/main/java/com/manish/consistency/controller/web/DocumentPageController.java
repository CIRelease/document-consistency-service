package com.manish.consistency.controller.web;

import java.util.List;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.StorageException;
import com.manish.consistency.exception.UnsupportedFileTypeException;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.service.conflict.ConflictService;
import com.manish.consistency.service.document.DocumentService;
import com.manish.consistency.service.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The Documents page: upload form and the list of documents in the workspace.
 */
@Controller
public class DocumentPageController {

	private static final Logger log = LoggerFactory.getLogger(DocumentPageController.class);

	private final DocumentService documentService;
	private final ConflictService conflictService;
	private final WorkspaceService workspaceService;

	public DocumentPageController(DocumentService documentService, ConflictService conflictService,
			WorkspaceService workspaceService) {
		this.documentService = documentService;
		this.conflictService = conflictService;
		this.workspaceService = workspaceService;
	}

	@GetMapping("/")
	public String documents(Model model) {
		model.addAttribute("documents", documentService.list(workspaceService.defaultWorkspaceId(), null));
		return "documents";
	}

	@GetMapping("/documents/{documentId}")
	public String document(@PathVariable long documentId, Model model) {
		model.addAttribute("document", documentService.get(documentId));
		List<ConflictResponse> conflicts = conflictService.listForDocument(documentId);
		model.addAttribute("openConflicts",
				conflicts.stream().filter(c -> c.status() != ConflictStatus.AUTO_DISMISSED).toList());
		model.addAttribute("dismissedConflicts",
				conflicts.stream().filter(c -> c.status() == ConflictStatus.AUTO_DISMISSED).toList());
		model.addAttribute("facts", documentService.listFacts(documentId));
		model.addAttribute("chunks", documentService.listChunks(documentId));
		return "document";
	}

	@PostMapping("/documents")
	public String upload(@RequestParam(name = "file", required = false) MultipartFile file,
			HttpServletRequest request, RedirectAttributes redirect) {
		// With no file chosen, browsers send a part with an empty filename. A named but empty file is left to the
		// service, which reports it as empty.
		if (file == null || file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()) {
			redirect.addFlashAttribute("errorMessage", "Choose a file to upload.");
			return "redirect:/";
		}
		long workspaceId = workspaceService.defaultWorkspaceId();
		try {
			DocumentResponse document = documentService.upload(workspaceId, file, AnalystSession.get(request));
			redirect.addFlashAttribute("successMessage",
					"Uploaded " + document.originalFilename() + " as document " + document.id() + ".");
		}
		catch (InvalidRequestException | UnsupportedFileTypeException | InvalidStateException ex) {
			redirect.addFlashAttribute("errorMessage", ex.getMessage());
		}
		catch (StorageException ex) {
			log.error("File storage failed for page upload (workspace {})", workspaceId, ex);
			redirect.addFlashAttribute("errorMessage", "The file could not be stored. Please try again.");
		}
		return "redirect:/";
	}
}
