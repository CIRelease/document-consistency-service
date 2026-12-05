-- Records which analyst accepted or rejected the document, alongside decided_at.
ALTER TABLE document ADD COLUMN decided_by VARCHAR(100) NULL AFTER decided_at;
