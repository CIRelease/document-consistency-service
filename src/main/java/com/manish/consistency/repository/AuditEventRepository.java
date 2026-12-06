package com.manish.consistency.repository;

import java.util.List;

import com.manish.consistency.model.audit.AuditEvent;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Append-only access to the audit log: events can be saved and read, never updated or deleted.
 */
public interface AuditEventRepository extends Repository<AuditEvent, Long> {

	AuditEvent save(AuditEvent event);

	@Query("""
			select e from AuditEvent e left join fetch e.document
			where e.workspace.id = :workspaceId
			order by e.occurredAt desc, e.id desc""")
	List<AuditEvent> findRecent(@Param("workspaceId") Long workspaceId, Limit limit);

	List<AuditEvent> findByDocumentIdOrderByIdAsc(Long documentId);
}
