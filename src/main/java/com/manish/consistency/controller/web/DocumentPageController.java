package com.manish.consistency.controller.web;

import java.util.List;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.StorageException;
import com.manish.consistency.exception.UnsupportedFileTypeException;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.document.DocumentStatus;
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
 * The Documents page (upload form and the list of documents, with their open conflicts) and the page of one
 * document.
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
		long workspaceId = workspaceService.defaultWorkspaceId();
		model.addAttribute("documents", documentService.list(workspaceId, null));
		model.addAttribute("openCounts", conflictService.openCountsByWorkspace(workspaceId));
		return "documents";
	}

	/**
	 * The document page shows only what the decision needs, by status. Facts, extracted text and pairs dismissed
	 * automatically are not rendered here: the page loads them from {@link DocumentDetailsPageController} when
	 * their row is opened.
	 *
	 * @param change a resolved conflict to show in full again, so its decision can be changed
	 */
	@GetMapping("/documents/{documentId}")
	public String document(@PathVariable long documentId, @RequestParam(required = false) Long change,
			Model model) {
		DocumentResponse document = documentService.get(documentId);
		model.addAttribute("document", document);
		model.addAttribute("change", change);
		model.addAttribute("supersededBy", documentService.supersededBy(documentId));
		DocumentStatus status = document.status();
		boolean processing = status == DocumentStatus.UPLOADED || status == DocumentStatus.PROCESSING;
		model.addAttribute("processing", processing);
		if (processing) {
			return "document";
		}
		model.addAttribute("counts", documentService.counts(documentId));
		List<ConflictResponse> conflicts = conflictService.listForDocument(documentId);
		List<ConflictResponse> shown = conflicts.stream()
				.filter(c -> c.status() != ConflictStatus.AUTO_DISMISSED).toList();
		List<ConflictResponse> repository = shown.stream()
				.filter(c -> c.scope() == ConflictScope.CROSS_DOCUMENT).toList();
		List<ConflictResponse> within = shown.stream()
				.filter(c -> c.scope() == ConflictScope.WITHIN_DOCUMENT).toList();
		model.addAttribute("repositoryConflicts", repository);
		model.addAttribute("withinConflicts", within);
		model.addAttribute("conflictGroups", List.of(new ConflictGroup("Against the repository", repository),
				new ConflictGroup("Within this document", within)));
		model.addAttribute("dismissedCount", conflicts.size() - shown.size());
		model.addAttribute("resolutions", conflicts.stream().filter(c -> c.resolution() != null).toList());
		if (status == DocumentStatus.REVIEW_REQUIRED) {
			model.addAttribute("summary", conflictService.openSummary(documentId));
		}
		return "document";
	}

	/** A titled group of conflicts on the document page. */
	public record ConflictGroup(String title, List<ConflictResponse> conflicts) {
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
