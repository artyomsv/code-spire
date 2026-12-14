-- How far the checks of a waiting or skipped review are, for the badge on the Reviews list
-- (docs/superpowers/plans/2026-12-14-reviews-list-checks-badge-repo-filter.md).
--
-- The counts of the last read that gave them: the checks the wait counts (the required ones when the forge marks any).
-- NULL means unknown: no read yet, a check list that was cut short, or a run from before V140. Never 0 for unknown.
-- A skipped run keeps the counts of the read that skipped it; a later round's admission clears them.
ALTER TABLE review_checks_wait
    ADD COLUMN checks_done   INT,
    ADD COLUMN checks_failed INT,
    ADD COLUMN checks_total  INT;
