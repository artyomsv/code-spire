-- Only newly processed terminal failures have an outcome. Keep the decision alongside the
-- normalized cause because OUT_OF_MEMORY and EVICTED both normalize to SANDBOX_LOST.
ALTER TABLE work_prepare_effect
    ADD COLUMN failure_cause TEXT,
    ADD COLUMN failure_transient BOOLEAN,
    ADD CONSTRAINT draft_failure_pair CHECK ((failure_cause IS NULL) = (failure_transient IS NULL));
