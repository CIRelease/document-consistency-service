package com.manish.consistency.service.workspace;

import com.manish.consistency.exception.ResourceNotFoundException;
import com.manish.consistency.model.workspace.Workspace;
import com.manish.consistency.repository.WorkspaceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lookup of workspaces. This first version has a single workspace: the first row of the table.
 */
@Service
@Transactional(readOnly = true)
public class WorkspaceService {

	private final WorkspaceRepository workspaceRepository;

	public WorkspaceService(WorkspaceRepository workspaceRepository) {
		this.workspaceRepository = workspaceRepository;
	}

	/** The id of the workspace used by the pages. */
	public long defaultWorkspaceId() {
		return workspaceRepository.findFirstByOrderByIdAsc()
				.map(Workspace::getId)
				.orElseThrow(() -> new IllegalStateException("No workspace exists; check the database migrations."));
	}

	/** The workspace with this id, or a 404. */
	public Workspace require(long workspaceId) {
		return workspaceRepository.findById(workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace " + workspaceId + " was not found."));
	}
}
