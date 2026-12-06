package com.manish.consistency.controller.web;

import com.manish.consistency.service.audit.AuditService;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The Audit log page: recent events in the workspace, newest first.
 */
@Controller
public class AuditPageController {

	private final AuditService auditService;
	private final WorkspaceService workspaceService;

	public AuditPageController(AuditService auditService, WorkspaceService workspaceService) {
		this.auditService = auditService;
		this.workspaceService = workspaceService;
	}

	@GetMapping("/audit")
	public String audit(Model model) {
		model.addAttribute("events", auditService.recentEvents(workspaceService.defaultWorkspaceId()));
		model.addAttribute("limit", AuditService.RECENT_LIMIT);
		return "audit";
	}
}
