package com.manish.consistency.controller.api;

import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.service.conflict.ConflictResolutionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Resolve conflicts.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Conflicts", description = "Record the analyst's decision on each conflict")
public class ConflictController {

	private final ConflictResolutionService conflictResolutionService;

	public ConflictController(ConflictResolutionService conflictResolutionService) {
		this.conflictResolutionService = conflictResolutionService;
	}

	@PostMapping(path = "/conflicts/{conflictId}/resolution", consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "Resolve a conflict",
			description = "Records (or replaces) the analyst's decision while the document is in review. Against the "
					+ "repository: KEEP_NEW, KEEP_EXISTING, BOTH_VALID or NOT_A_CONFLICT. Within the document: "
					+ "KEEP_THIS (with the factId to keep), BOTH_VALID or NOT_A_CONFLICT. No fact changes until the "
					+ "document is accepted.")
	@ApiResponse(responseCode = "200", description = "The conflict with its resolution")
	@ApiResponse(responseCode = "400", description = "Invalid analyst name, resolution, factId or note",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Conflict not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The document is not in review, or the conflict changed meanwhile",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public ConflictResponse resolve(@PathVariable long conflictId, @Valid @RequestBody ResolutionRequest request,
			@Parameter(in = ParameterIn.HEADER, required = true,
					description = "Name of the analyst making the change (identification only), 2 to 60 characters")
			@RequestHeader(DocumentController.ANALYST_HEADER) String analystName) {
		return conflictResolutionService.resolve(conflictId, request, analystName);
	}
}
