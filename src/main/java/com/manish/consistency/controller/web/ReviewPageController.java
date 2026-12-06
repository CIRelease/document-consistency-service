package com.manish.consistency.controller.web;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.service.conflict.ConflictResolutionService;
import com.manish.consistency.service.document.DocumentDecisionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The review forms on the document page: resolve a conflict, accept, reject. Each one posts, calls the same service
 * as the REST API, and redirects back to the document page with a message (POST-redirect-GET).
 */
@Controller
public class ReviewPageController {

	static final String CONCURRENT_CHANGE = "Someone else changed this document at the same time. Check the page "
			+ "and try again.";

	private final ConflictResolutionService resolutionService;
	private final DocumentDecisionService decisionService;

	public ReviewPageController(ConflictResolutionService resolutionService, DocumentDecisionService decisionService) {
		this.resolutionService = resolutionService;
		this.decisionService = decisionService;
	}

	/**
	 * @param decision   a resolution name, or {@code KEEP_THIS:<factId>} from a "Keep this" button
	 * @param documentId the document the conflict belongs to, for the redirect
	 */
	@PostMapping("/conflicts/{conflictId}/resolution")
	public String resolve(@PathVariable long conflictId, @RequestParam String decision,
			@RequestParam(required = false) String note, @RequestParam long documentId, HttpServletRequest request,
			RedirectAttributes redirect) {
		try {
			ConflictResponse conflict = resolutionService.resolve(conflictId, parse(decision, note),
					AnalystSession.get(request));
			redirect.addFlashAttribute("successMessage", "Conflict resolved.");
			return "redirect:/documents/" + conflict.fact().documentId();
		}
		catch (InvalidRequestException | InvalidStateException | ResourceNotFoundException ex) {
			redirect.addFlashAttribute("errorMessage", ex.getMessage());
		}
		catch (OptimisticLockingFailureException | PessimisticLockingFailureException ex) {
			redirect.addFlashAttribute("errorMessage", CONCURRENT_CHANGE);
		}
		return "redirect:/documents/" + documentId;
	}

	@PostMapping("/documents/{documentId}/accept")
	public String accept(@PathVariable long documentId, HttpServletRequest request, RedirectAttributes redirect) {
		try {
			decisionService.accept(documentId, AnalystSession.get(request));
			redirect.addFlashAttribute("successMessage", "Document accepted.");
		}
		catch (InvalidRequestException | InvalidStateException | ResourceNotFoundException ex) {
			redirect.addFlashAttribute("errorMessage", ex.getMessage());
		}
		catch (OptimisticLockingFailureException | PessimisticLockingFailureException ex) {
			redirect.addFlashAttribute("errorMessage", CONCURRENT_CHANGE);
		}
		return "redirect:/documents/" + documentId;
	}

	@PostMapping("/documents/{documentId}/reject")
	public String reject(@PathVariable long documentId, @RequestParam(required = false) String reason,
			HttpServletRequest request, RedirectAttributes redirect) {
		try {
			decisionService.reject(documentId, reason, AnalystSession.get(request));
			redirect.addFlashAttribute("successMessage", "Document rejected.");
		}
		catch (InvalidRequestException | InvalidStateException | ResourceNotFoundException ex) {
			redirect.addFlashAttribute("errorMessage", ex.getMessage());
		}
		catch (OptimisticLockingFailureException | PessimisticLockingFailureException ex) {
			redirect.addFlashAttribute("errorMessage", CONCURRENT_CHANGE);
		}
		return "redirect:/documents/" + documentId;
	}

	/** "BOTH_VALID" → BOTH_VALID; "KEEP_THIS:42" → KEEP_THIS keeping fact 42. */
	static ResolutionRequest parse(String decision, String note) {
		String value = decision == null ? "" : decision.strip();
		Long factId = null;
		int colon = value.indexOf(':');
		if (colon >= 0) {
			try {
				factId = Long.valueOf(value.substring(colon + 1));
			}
			catch (NumberFormatException ex) {
				throw new InvalidRequestException("Unknown decision.");
			}
			value = value.substring(0, colon);
		}
		try {
			return new ResolutionRequest(ConflictResolution.valueOf(value), factId, note);
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidRequestException("Unknown decision.");
		}
	}
}
