-- The round limit's hold is gone: V144 (released in v0.2.18) cleared these two columns of V138, and the one-release
-- guard that still wrote round_limit_head for an older review worker's held post is removed with this migration
-- (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4). An orchestrator from before v0.2.18
-- reads round_limit_head when it starts the round count again, so stop every such orchestrator before this runs.
ALTER TABLE review_status DROP COLUMN IF EXISTS round_limit_head;
ALTER TABLE review_status DROP COLUMN IF EXISTS round_limit_raised_at;
