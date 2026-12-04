-- Review quality increment 6c: a harness review's wall clock scales with its diff.
-- The diff statistics live only on DiffFetched; the harness run is launched later, from HarnessReviewPrepared, so the
-- size is kept on the review row for the commit it was measured at. run_deadline_at is when the running harness review
-- may end at the latest: until then a review with no progress is not stalled (REVIEW_STUCK).
ALTER TABLE review_status
    ADD COLUMN diff_commit TEXT,
    ADD COLUMN diff_bytes BIGINT,
    ADD COLUMN diff_truncated BOOLEAN,
    ADD COLUMN run_deadline_at TIMESTAMPTZ;
