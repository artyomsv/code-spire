-- The round limit holds nothing any more: from the limit it posts a new Blocker anywhere and a new Major on a changed
-- line, and these block at the repository's level as in any round
-- (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md). No code reads or writes the two
-- columns of V138's hold now; clearing them ends every standing hold, its land wait and its attention row (the row was
-- derived from round_limit_raised_at). The columns are dropped in a later release, once no running orchestrator from
-- before this change can read them.
UPDATE review_status SET round_limit_head = NULL, round_limit_raised_at = NULL
 WHERE round_limit_head IS NOT NULL OR round_limit_raised_at IS NOT NULL;
