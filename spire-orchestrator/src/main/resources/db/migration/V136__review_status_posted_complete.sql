-- Round-aware re-review, slice 2 (docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md §4).
--
-- From round 2 the review model reads only what changed since the last posted head. That is safe only when the posted
-- review read the whole change: not degraded, no changed file left out of its diff, and a diff the forge did not cut
-- (diff_truncated for the same commit). outcome_complete is written with each review outcome, with the token of the run
-- it belongs to (outcome_run_token); posted_complete is copied from it when that same run's review is posted, beside
-- last_posted_commit, and the next round's prior run reads it. A post from another run (a late post of an earlier run
-- of the same head) copies FALSE.
--
-- FALSE for every existing row: whether an earlier review read the whole change is not known, so the next round of each
-- open pull request reads the whole change once.
ALTER TABLE review_status ADD COLUMN outcome_complete BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE review_status ADD COLUMN outcome_run_token TEXT;
ALTER TABLE review_status ADD COLUMN posted_complete BOOLEAN NOT NULL DEFAULT FALSE;
