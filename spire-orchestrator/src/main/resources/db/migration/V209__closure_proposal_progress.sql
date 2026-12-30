-- Progress belongs to a targeted retry. Reopening or retiring the item discards it.
ALTER TABLE work_closure_recheck
    ADD COLUMN proposal_basis TEXT,
    ADD COLUMN proposals_checked INTEGER NOT NULL DEFAULT 0;
