-- Review quality increment 6c: a harness review's wall clock scales with its diff.
-- The diff statistics live only on DiffFetched; the harness run is launched later, from HarnessReviewPrepared, so the
-- size is kept on the review row for the commit it was measured at.
ALTER TABLE review_status
    ADD COLUMN diff_commit TEXT,
    ADD COLUMN diff_bytes BIGINT,
    ADD COLUMN diff_truncated BOOLEAN;

-- The wall clock a review run was admitted with, written with its row before the command is sent, so REVIEW_STUCK
-- waits for that run's own allowance whatever the configuration says later (review of PR #495). Null on older rows.
ALTER TABLE factory_run ADD COLUMN wall_clock_seconds BIGINT;
