-- Review decisions: the analyst's resolution of each conflict, and the accept or reject decision on a document.
-- Source documents are never edited; decisions change fact and conflict statuses only.

-- The fact that replaced this one, set together with status SUPERSEDED when another document is accepted with
-- the resolution KEEP_NEW. The index serves the foreign key and "which facts did this fact replace" lookups.
ALTER TABLE fact
    ADD COLUMN superseded_by_fact_id BIGINT NULL AFTER status,
    ADD CONSTRAINT fk_fact_superseded_by FOREIGN KEY (superseded_by_fact_id) REFERENCES fact (id),
    ADD INDEX ix_fact_superseded_by (superseded_by_fact_id);

-- The fact kept by the resolution KEEP_THIS (one of the pair); NULL for every other resolution. The existing V5
-- columns resolution, decided_by, decided_at and note hold the rest of the decision.
-- CLOSED: the document was rejected while the conflict was still open.
ALTER TABLE conflict
    ADD COLUMN resolution_fact_id BIGINT NULL AFTER resolution,
    ADD CONSTRAINT fk_conflict_resolution_fact FOREIGN KEY (resolution_fact_id) REFERENCES fact (id),
    ADD CONSTRAINT ck_conflict_resolution CHECK (resolution IS NULL OR resolution IN
        ('KEEP_NEW', 'KEEP_EXISTING', 'KEEP_THIS', 'BOTH_VALID', 'NOT_A_CONFLICT')),
    -- COALESCE keeps both sides TRUE or FALSE: a NULL comparison would make the check pass unconditionally.
    ADD CONSTRAINT ck_conflict_resolution_fact CHECK
        ((resolution_fact_id IS NOT NULL) = (COALESCE(resolution, '') = 'KEEP_THIS')),
    DROP CHECK ck_conflict_status,
    ADD CONSTRAINT ck_conflict_status CHECK (status IN ('OPEN', 'AUTO_DISMISSED', 'RESOLVED', 'CLOSED'));

-- Why the analyst rejected the document (shown on its page; never in the audit payload).
ALTER TABLE document ADD COLUMN reject_reason VARCHAR(500) NULL AFTER decided_by;
