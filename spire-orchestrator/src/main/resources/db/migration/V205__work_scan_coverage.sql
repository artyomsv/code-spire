-- One pass at a time per source. Never persist ticket content here.
CREATE TABLE work_scan_seen (
    source_id UUID NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
    issue_id TEXT NOT NULL,
    PRIMARY KEY (source_id, issue_id)
);

ALTER TABLE work_scan_candidate
    ADD COLUMN closure_only BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN title_due BOOLEAN NOT NULL DEFAULT false,
    ADD CHECK (NOT (stopped AND closure_only));

CREATE INDEX work_scan_candidate_issue ON work_scan_candidate(source_id, issue_id);
CREATE INDEX work_scan_candidate_next ON work_scan_candidate(source_id, title_due DESC, position);
