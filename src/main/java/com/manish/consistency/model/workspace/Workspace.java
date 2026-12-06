package com.manish.consistency.model.workspace;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One organisation's document repository.
 */
@Entity
@Table(name = "workspace")
public class Workspace {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private String name;

	@Column(name = "company_number", length = 32)
	private String companyNumber;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected Workspace() {
	}

	public Long getId() {
		return id;
	}

	public String getName() {
		return name;
	}

	public String getCompanyNumber() {
		return companyNumber;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}
}
