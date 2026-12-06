package com.manish.consistency.controller.api;

import java.util.List;

import com.manish.consistency.dto.AuditEventResponse;
import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.workspace.WorkspaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read the audit log.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Audit log", description = "Append-only record of what happened and who did it")
public class AuditEventController {

	private final AuditService auditService;
	private final WorkspaceService workspaceService;

	public AuditEventController(AuditService auditService, WorkspaceService workspaceService) {
		this.auditService = auditService;
		this.workspaceService = workspaceService;
	}

	@GetMapping("/workspaces/{workspaceId}/audit-events")
	@Operation(summary = "List recent audit events", description = "Newest first, at most 200.")
	@ApiResponse(responseCode = "200", description = "The events")
	@ApiResponse(responseCode = "404", description = "Workspace not found",
			content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
					schema = @Schema(implementation = ProblemDetail.class)))
	public List<AuditEventResponse> list(@PathVariable long workspaceId) {
		workspaceService.require(workspaceId);
		return auditService.recentEvents(workspaceId);
	}
}
