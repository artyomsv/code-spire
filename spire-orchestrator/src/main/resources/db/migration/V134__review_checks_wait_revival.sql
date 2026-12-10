-- A skipped run is reviewed again when its checks pass on a re-run of the same commit (ADR-047, amended 2026-12-10).
--
-- 'reviving': a skipped run whose checks read green, claimed for revival. It is the recoverable intent: a process that
-- dies after the aggregate accepted the new round, but before its wait or its start was recorded, leaves the row here,
-- and the sweep finishes it. A revival whose round waits for its checks replaces the row (a later round); one that
-- starts at once ("Immediately") ends it as 'revived'.
ALTER TABLE review_checks_wait DROP CONSTRAINT review_checks_wait_state_known;
ALTER TABLE review_checks_wait ADD CONSTRAINT review_checks_wait_state_known
    CHECK (state IN ('admitted', 'waiting', 'starting', 'starting_unfinished', 'skipping', 'started', 'skipped',
                     'timed_out', 'reviving', 'revived'));

-- A check webhook looks for skipped runs on its head, as it looks for waiting ones (review_checks_wait_head).
CREATE INDEX review_checks_wait_skipped_head ON review_checks_wait (repository_id, head_commit) WHERE state = 'skipped';

-- The sweep's second claim: skipped runs to read again, and revivals to finish. Terminal rows accumulate, so neither
-- query may scan them; review_checks_wait_due covers the waits only.
CREATE INDEX review_checks_wait_recheck_due ON review_checks_wait (next_read_at) WHERE state IN ('skipped', 'reviving');

-- How a revival's round starts, fixed under the round lock before the aggregate accepts it: true waits for its checks,
-- false starts at once. Recovery uses it, never the repository's setting at recovery time, so a setting changed after
-- an immediate start was sent never turns that started round into a new check wait. NULL outside 'reviving'.
ALTER TABLE review_checks_wait ADD COLUMN revival_waits BOOLEAN;
