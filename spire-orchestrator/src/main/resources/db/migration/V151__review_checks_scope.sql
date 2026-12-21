-- Which checks "Start review: After checks finish" waits for (artyomsv/code-spire#627).
--
-- checks_scope: REQUIRED waits for the checks GitHub requires for the pull request, and for every check when it
-- requires none; ALL waits for every check reported on the head. In both, a required check the target branch expects
-- that has not reported yet is counted pending. REQUIRED is what every repository did before this column, so it is the
-- default for the rows that exist and for a new one that sends no choice. Kept whatever "Start review" says, so a
-- repository switched to "Immediately" and back keeps its choice.
ALTER TABLE repository ADD COLUMN checks_scope TEXT NOT NULL DEFAULT 'REQUIRED'
    CONSTRAINT repository_checks_scope_known CHECK (checks_scope IN ('REQUIRED', 'ALL'));

-- The set the last read's counts cover, for the label on the Reviews list: REQUIRED, or ALL (chosen, or the fallback
-- when nothing is required). NULL with the counts, and NULL for counts stored before V151: no label is guessed.
ALTER TABLE review_checks_wait ADD COLUMN checks_scope TEXT
    CONSTRAINT review_checks_wait_checks_scope_known CHECK (checks_scope IN ('REQUIRED', 'ALL'));

-- failed_checks now also names, for a review started on the timeout (starting_unfinished, timed_out), the required
-- checks that never reported on the head; NULL when every one did.
COMMENT ON COLUMN review_checks_wait.failed_checks IS
    'skip: the failed checks; start on the timeout: the required checks that never reported';
