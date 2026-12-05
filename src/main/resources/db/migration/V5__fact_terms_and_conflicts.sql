-- Conflict detection: the content words of each fact (for candidate lookup) and the reshaped conflict table.
-- The V1 conflict table was a placeholder, never used by any code, so it holds no rows and is replaced. Only the
-- audit_event foreign key to it is dropped and re-added.

ALTER TABLE audit_event DROP FOREIGN KEY fk_audit_event_conflict;

DROP TABLE conflict;

-- Content words of a fact's entity and attribute (folded, stop words removed, simple plurals folded), written
-- with the facts. Candidate facts for conflict detection are found by shared terms, not by equal attribute keys.
CREATE TABLE fact_term (
    fact_id      BIGINT      NOT NULL,
    workspace_id BIGINT      NOT NULL,
    term         VARCHAR(64) NOT NULL,
    -- One row per term per fact. Also serves "the terms of these facts" and the foreign key to fact.
    CONSTRAINT pk_fact_term PRIMARY KEY (fact_id, term),
    CONSTRAINT fk_fact_term_fact FOREIGN KEY (fact_id) REFERENCES fact (id),
    CONSTRAINT fk_fact_term_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    -- Candidate lookup: equality on workspace and term, with fact_id in the index, so posting lists and
    -- GROUP BY fact_id are read from the index alone. The leading workspace_id also serves fk_fact_term_workspace.
    INDEX ix_fact_term_lookup (workspace_id, term, fact_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- A pair of facts that may disagree, found while a document was processed. fact_id belongs to the document under
-- review; other_fact_id is a CURRENT fact of another document (CROSS_DOCUMENT) or another fact of the same
-- document (WITHIN_DOCUMENT). The analyst makes every final decision.
CREATE TABLE conflict (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    workspace_id      BIGINT        NOT NULL,
    document_id       BIGINT        NOT NULL,
    fact_id           BIGINT        NOT NULL,
    other_fact_id     BIGINT        NOT NULL,
    scope             VARCHAR(16)   NOT NULL,
    -- The judge's proposal; AMBIGUOUS when the judge could not answer or was not asked.
    proposed_category VARCHAR(32)   NOT NULL,
    -- The model's own estimate (not a calibrated probability); NULL when the pair was not judged.
    confidence        DECIMAL(3, 2) NULL,
    rationale         VARCHAR(1000) NOT NULL,
    -- Content-word similarity of the two facts (Dice coefficient), 0 to 1.
    similarity        DECIMAL(4, 3) NOT NULL,
    detection_method  VARCHAR(24)   NOT NULL,
    -- Prompt version and model of the judge; NULL when the pair was not judged.
    prompt_version    VARCHAR(64)   NULL,
    model             VARCHAR(64)   NULL,
    status            VARCHAR(16)   NOT NULL,
    -- Filled in by the analyst's decision (Step 6 adds the allowed resolution values).
    resolution        VARCHAR(32)   NULL,
    decided_by        VARCHAR(100)  NULL,
    decided_at        DATETIME(6)   NULL,
    note              VARCHAR(1000) NULL,
    created_at        DATETIME(6)   NOT NULL,
    version           BIGINT        NOT NULL DEFAULT 0,
    -- The pair in a fixed order, so the same two facts can never be stored twice, whichever way round.
    pair_low          BIGINT GENERATED ALWAYS AS (LEAST(fact_id, other_fact_id)) STORED,
    pair_high         BIGINT GENERATED ALWAYS AS (GREATEST(fact_id, other_fact_id)) STORED,
    CONSTRAINT pk_conflict PRIMARY KEY (id),
    CONSTRAINT fk_conflict_workspace FOREIGN KEY (workspace_id) REFERENCES workspace (id),
    CONSTRAINT fk_conflict_document FOREIGN KEY (document_id) REFERENCES document (id),
    CONSTRAINT fk_conflict_fact FOREIGN KEY (fact_id) REFERENCES fact (id),
    CONSTRAINT fk_conflict_other_fact FOREIGN KEY (other_fact_id) REFERENCES fact (id),
    CONSTRAINT uk_conflict_pair UNIQUE (pair_low, pair_high),
    CONSTRAINT ck_conflict_distinct_facts CHECK (fact_id <> other_fact_id),
    CONSTRAINT ck_conflict_scope CHECK (scope IN ('WITHIN_DOCUMENT', 'CROSS_DOCUMENT')),
    CONSTRAINT ck_conflict_category CHECK (proposed_category IN
        ('CONTRADICTION', 'LEGITIMATE_UPDATE', 'NOT_A_CONFLICT', 'AMBIGUOUS')),
    CONSTRAINT ck_conflict_confidence CHECK (confidence IS NULL OR confidence BETWEEN 0 AND 1),
    CONSTRAINT ck_conflict_similarity CHECK (similarity BETWEEN 0 AND 1),
    CONSTRAINT ck_conflict_detection_method CHECK (detection_method IN
        ('LLM_JUDGE', 'JUDGE_FAILED', 'NOT_JUDGED_LIMIT')),
    CONSTRAINT ck_conflict_status CHECK (status IN ('OPEN', 'AUTO_DISMISSED', 'RESOLVED')),
    -- A document's conflicts (page, API) and its open count (acceptance check). Also serves fk_conflict_document.
    INDEX ix_conflict_document (document_id, status),
    INDEX ix_conflict_fact (fact_id),
    -- Conflicts that touch a current fact. Also serves fk_conflict_other_fact.
    INDEX ix_conflict_other_fact (other_fact_id),
    INDEX ix_conflict_workspace (workspace_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

ALTER TABLE audit_event
    ADD CONSTRAINT fk_audit_event_conflict FOREIGN KEY (conflict_id) REFERENCES conflict (id);
