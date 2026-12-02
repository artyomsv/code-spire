-- The dashboard lists are read a page at a time (docs/superpowers/specs/2026-12-02-server-pagination-design.md).
-- A page is ordered by time and then by id, so two rows with one timestamp keep their places between reads; each
-- index below holds that whole order, so a page needs no sort step.
--
-- The reviews list reads live reviews by default and every review when archived ones are shown. The two new review
-- indexes replace the two that held updated_at alone.
DROP INDEX IF EXISTS idx_review_status_updated;
DROP INDEX IF EXISTS review_status_live_updated;
CREATE INDEX review_status_page_order ON review_status (updated_at DESC, review_id DESC);
CREATE INDEX review_status_live_page_order ON review_status (updated_at DESC, review_id DESC)
    WHERE archived_at IS NULL;

CREATE INDEX factory_run_page_order ON factory_run (started_at DESC, run_id DESC);
