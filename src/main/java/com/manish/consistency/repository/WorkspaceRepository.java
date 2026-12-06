package com.manish.consistency.repository;

import java.util.Optional;

import com.manish.consistency.model.workspace.Workspace;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceRepository extends JpaRepository<Workspace, Long> {

	Optional<Workspace> findFirstByOrderByIdAsc();
}
