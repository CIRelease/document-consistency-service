package com.manish.consistency.controller.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.service.conflict.ConflictService;
import com.manish.consistency.service.document.DocumentService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * The parts of a document page that load on demand: its status (polled while it is processed) and the server-rendered
 * fragments of its collapsed rows. They call the same services as the REST API, never the API itself.
 */
@Controller
public class DocumentDetailsPageController {

	private final DocumentService documentService;
	private final ConflictService conflictService;

	public DocumentDetailsPageController(DocumentService documentService, ConflictService conflictService) {
		this.documentService = documentService;
		this.conflictService = conflictService;
	}

	/** The document's status as plain text, for the page's polling script. */
	@GetMapping(path = "/documents/{documentId}/status", produces = MediaType.TEXT_PLAIN_VALUE)
	@ResponseBody
	public String status(@PathVariable long documentId) {
		return documentService.get(documentId).status().name();
	}

	@GetMapping("/documents/{documentId}/dismissed")
	public String dismissed(@PathVariable long documentId, Model model) {
		model.addAttribute("document", documentService.get(documentId));
		List<ConflictResponse> dismissed = conflictService.listForDocument(documentId).stream()
				.filter(c -> c.status() == ConflictStatus.AUTO_DISMISSED).toList();
		model.addAttribute("dismissed", dismissed);
		return "fragments/document-details :: dismissed";
	}

	/** Facts found in the text in one table, and spreadsheet facts grouped by sheet. */
	@GetMapping("/documents/{documentId}/facts")
	public String facts(@PathVariable long documentId, Model model) {
		List<FactResponse> facts = documentService.listFacts(documentId);
		Map<String, List<FactResponse>> bySheet = new LinkedHashMap<>();
		facts.stream().filter(f -> f.source() == FactSource.SPREADSHEET)
				.forEach(f -> bySheet.computeIfAbsent(f.entity(), sheet -> new ArrayList<>()).add(f));
		model.addAttribute("textFacts", facts.stream().filter(f -> f.source() == FactSource.LLM).toList());
		model.addAttribute("sheets", bySheet);
		return "fragments/document-details :: facts";
	}

	@GetMapping("/documents/{documentId}/chunks")
	public String chunks(@PathVariable long documentId, Model model) {
		model.addAttribute("chunks", documentService.listChunks(documentId));
		return "fragments/document-details :: chunks";
	}
}
