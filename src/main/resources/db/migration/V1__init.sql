-- Initial schema for the Document Consistency Service.
-- Enum columns are stored as strings and guarded by CHECK constraints. Timestamps are UTC, DATETIME(6).
-- Nothing is ever deleted, so foreign keys have no cascading actions.

CREATE TABLE workspace (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    name           VARCHAR(255) NOT NULL,
    company_number VARCHAR(32)  NULL,
    aliases        JSON         NULL,
    created_at     DATETIME(6)  NOT NULL,
    CONSTRAINT pk_workspace PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE document (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    workspace_id      BIGINT        NOT NULL,
    original_filename VARCHAR(255)  NOT NULL,
    file_format       VARCHAR(8)    NOT NULL,
    sha256            CHAR(64)      NOT NULL,
    size_bytes        BIGINT        NOT NULL,
    storage_path      VARCHAR(512)  NOT NULL,
    status            VARCHAR(32)   NOT NULL,
    failure_reason    VARCHAR(1000) NULL,
    uploaded_by       VARCHAR(255)  NOT NULL,
    uploaded_at       DATETIME(6)   NOT NULL,
    decided_at        DATETIME(6)   NULL,
    version           BIGINT        NOT NULL DEFAULT 0,
    -- Duplicate guard that ignores dead uploads: a REJECTED or FAILED document drops out of the unique key
    -- (NULLs never collide), so the same file can be uploaded again, while two live copies remain impossible.
    active_sha256     CHAR(64) GENERATED ALWAYS AS (
                          CASE WHEN status IN ('REJECTED', 'FAILED') THEN NULL ELSE sha256 END
                      ) STORED,
    CONSTRAINT pk_document PRIMARY KEY (id),
    CONSTRAINT fk_document_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    CONSTRAINT uk_document_workspace_active_sha256 UNIQUE (workspace_id, active_sha256),
    CONSTRAINT ck_document_file_format CHECK (file_format IN ('PDF', 'DOCX', 'XLSX')),
    CONSTRAINT ck_document_status CHECK (status IN
        ('UPLOADED', 'PROCESSING', 'REVIEW_REQUIRED', 'ACCEPTED', 'REJECTED', 'FAILED')),
    CONSTRAINT ck_document_size_bytes CHECK (size_bytes >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE document_chunk (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    document_id    BIGINT       NOT NULL,
    seq            INT          NOT NULL,
    location_type  VARCHAR(16)  NOT NULL,
    location_label VARCHAR(255) NOT NULL,
    heading        VARCHAR(500) NULL,
    text           MEDIUMTEXT   NOT NULL,
    CONSTRAINT pk_document_chunk PRIMARY KEY (id),
    CONSTRAINT fk_document_chunk_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT uk_document_chunk_document_seq UNIQUE (document_id, seq),
    CONSTRAINT ck_document_chunk_location_type CHECK (location_type IN
        ('PAGE', 'PARAGRAPH', 'TABLE_CELL', 'SHEET_CELL'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE fact (
    id                    BIGINT         NOT NULL AUTO_INCREMENT,
    workspace_id          BIGINT         NOT NULL,
    document_id           BIGINT         NOT NULL,
    chunk_id              BIGINT         NOT NULL,
    subject_key           VARCHAR(255)   NOT NULL,
    subject_label         VARCHAR(500)   NOT NULL,
    attribute_key         VARCHAR(255)   NOT NULL,
    attribute_label       VARCHAR(500)   NOT NULL,
    scope                 VARCHAR(255)   NULL,
    value_type            VARCHAR(16)    NOT NULL,
    value_raw             VARCHAR(1000)  NOT NULL,
    value_number          DECIMAL(20, 6) NULL,
    value_text            VARCHAR(2000)  NULL,
    value_unit            VARCHAR(32)    NULL,
    valid_from            DATE           NULL,
    valid_to              DATE           NULL,
    quote                 TEXT           NOT NULL,
    location_label        VARCHAR(255)   NOT NULL,
    -- DISCARDED: the fact came from a rejected or failed upload; it is never compared but kept for audit.
    status                VARCHAR(16)    NOT NULL,
    superseded_by_fact_id BIGINT         NULL,
    created_at            DATETIME(6)    NOT NULL,
    CONSTRAINT pk_fact PRIMARY KEY (id),
    CONSTRAINT fk_fact_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    CONSTRAINT fk_fact_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT fk_fact_chunk FOREIGN KEY (chunk_id) REFERENCES document_chunk (id),
    CONSTRAINT fk_fact_superseded_by FOREIGN KEY (superseded_by_fact_id) REFERENCES fact (id),
    CONSTRAINT ck_fact_value_type CHECK (value_type IN
        ('MONEY', 'PERCENT', 'DATE', 'DURATION', 'COUNT', 'NUMBER', 'PERSON', 'IDENTIFIER', 'ADDRESS', 'TEXT')),
    CONSTRAINT ck_fact_status CHECK (status IN ('PENDING', 'CURRENT', 'SUPERSEDED', 'INCORRECT', 'DISCARDED')),
    CONSTRAINT ck_fact_valid_range CHECK (valid_from IS NULL OR valid_to IS NULL OR valid_from <= valid_to),
    INDEX ix_fact_lookup (workspace_id, subject_key, attribute_key, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE conflict (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    document_id      BIGINT        NOT NULL,
    new_fact_id      BIGINT        NOT NULL,
    existing_fact_id BIGINT        NULL,
    kind             VARCHAR(16)   NOT NULL,
    category         VARCHAR(32)   NOT NULL,
    confidence       DECIMAL(3, 2) NOT NULL,
    explanation      TEXT          NOT NULL,
    detected_by      VARCHAR(8)    NOT NULL,
    resolution       VARCHAR(32)   NULL,
    resolution_note  TEXT          NULL,
    resolved_by      VARCHAR(255)  NULL,
    resolved_at      DATETIME(6)   NULL,
    CONSTRAINT pk_conflict PRIMARY KEY (id),
    CONSTRAINT fk_conflict_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT fk_conflict_new_fact FOREIGN KEY (new_fact_id) REFERENCES fact (id),
    CONSTRAINT fk_conflict_existing_fact FOREIGN KEY (existing_fact_id) REFERENCES fact (id),
    CONSTRAINT ck_conflict_kind CHECK (kind IN ('CROSS_DOCUMENT', 'WITHIN_DOCUMENT')),
    CONSTRAINT ck_conflict_category CHECK (category IN ('CONTRADICTION', 'LIKELY_UPDATE', 'POSSIBLE_CONFLICT')),
    CONSTRAINT ck_conflict_confidence CHECK (confidence BETWEEN 0 AND 1),
    CONSTRAINT ck_conflict_detected_by CHECK (detected_by IN ('RULE', 'LLM')),
    CONSTRAINT ck_conflict_resolution CHECK (resolution IS NULL OR resolution IN
        ('ACCEPT_NEW_SUPERSEDE_EXISTING', 'NEW_IS_WRONG', 'EXISTING_IS_WRONG', 'NOT_A_CONFLICT')),
    INDEX ix_conflict_document (document_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE audit_event (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT       NOT NULL,
    document_id  BIGINT       NULL,
    conflict_id  BIGINT       NULL,
    event_type   VARCHAR(64)  NOT NULL,
    actor        VARCHAR(255) NOT NULL,
    payload      JSON         NULL,
    occurred_at  DATETIME(6)  NOT NULL,
    CONSTRAINT pk_audit_event PRIMARY KEY (id),
    CONSTRAINT fk_audit_event_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    CONSTRAINT fk_audit_event_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT fk_audit_event_conflict FOREIGN KEY (conflict_id) REFERENCES conflict (id),
    INDEX ix_audit_event_workspace_occurred (workspace_id, occurred_at),
    INDEX ix_audit_event_document (document_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
