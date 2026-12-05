-- Replaces the placeholder fact table from V1 (never used by any code, so it holds no rows) with the shape that
-- fact extraction writes. The conflict table is kept; only its two foreign keys to fact are dropped and re-added.

ALTER TABLE conflict DROP FOREIGN KEY fk_conflict_new_fact;
ALTER TABLE conflict DROP FOREIGN KEY fk_conflict_existing_fact;

DROP TABLE fact;

CREATE TABLE fact (
    id              BIGINT         NOT NULL AUTO_INCREMENT,
    workspace_id    BIGINT         NOT NULL,
    document_id     BIGINT         NOT NULL,
    chunk_id        BIGINT         NOT NULL,
    category        VARCHAR(32)    NOT NULL,
    entity          VARCHAR(255)   NOT NULL,
    attribute       VARCHAR(255)   NOT NULL,
    -- Lower-case, accent-free, punctuation-free form of attribute, used to find comparable facts.
    attribute_key   VARCHAR(255)   NOT NULL,
    -- Period or as-at date the value applies to; NULL when none is stated.
    qualifier       VARCHAR(255)   NULL,
    -- The value as written in the document.
    value_text      VARCHAR(1000)  NOT NULL,
    value_type      VARCHAR(16)    NOT NULL,
    -- Normalised value, parsed by code: amount, percentage points or plain number.
    value_number    DECIMAL(20, 6) NULL,
    -- ISO currency code for MONEY, unit word for NUMBER, DAYS/WEEKS/MONTHS/QUARTERS/YEARS for DURATION.
    value_unit      VARCHAR(32)    NULL,
    value_date      DATE           NULL,
    -- Set only when the duration converts to months exactly (months, quarters, years).
    duration_months DECIMAL(8, 2)  NULL,
    -- Exact span of the chunk's text that states the fact.
    quote           TEXT           NOT NULL,
    source          VARCHAR(16)    NOT NULL,
    status          VARCHAR(16)    NOT NULL,
    -- Prompt version and model that found the fact; NULL for facts read from spreadsheet cells by code.
    prompt_version  VARCHAR(64)    NULL,
    model           VARCHAR(64)    NULL,
    created_at      DATETIME(6)    NOT NULL,
    CONSTRAINT pk_fact PRIMARY KEY (id),
    CONSTRAINT fk_fact_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    CONSTRAINT fk_fact_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT fk_fact_chunk FOREIGN KEY (chunk_id) REFERENCES document_chunk (id),
    CONSTRAINT ck_fact_category CHECK (category IN ('FINANCIAL', 'DATE_DEADLINE', 'CONTRACT_TERM', 'POLICY_RULE',
        'ROLE_RESPONSIBILITY', 'HEADCOUNT', 'THRESHOLD_LIMIT', 'OTHER')),
    CONSTRAINT ck_fact_value_type CHECK (value_type IN ('MONEY', 'PERCENT', 'NUMBER', 'DATE', 'DURATION', 'TEXT')),
    CONSTRAINT ck_fact_source CHECK (source IN ('LLM', 'SPREADSHEET')),
    -- The whole lifecycle: PENDING until the document is decided, then CURRENT, SUPERSEDED or INCORRECT;
    -- DISCARDED for facts of a rejected document (kept for audit, never compared).
    CONSTRAINT ck_fact_status CHECK (status IN ('PENDING', 'CURRENT', 'SUPERSEDED', 'INCORRECT', 'DISCARDED')),
    -- Candidate lookup for conflict detection: current facts in a workspace with the same attribute key.
    -- Category is deliberately not part of the key: it is the least reliable field (labels vary between
    -- documents), so it is only a soft signal. The leading workspace_id also serves fk_fact_workspace.
    INDEX ix_fact_candidate (workspace_id, attribute_key, status),
    -- A document's facts in location order (API, page, within-document checks). Also serves fk_fact_document.
    INDEX ix_fact_document (document_id, chunk_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

ALTER TABLE conflict
    ADD CONSTRAINT fk_conflict_new_fact FOREIGN KEY (new_fact_id) REFERENCES fact (id),
    ADD CONSTRAINT fk_conflict_existing_fact FOREIGN KEY (existing_fact_id) REFERENCES fact (id);
