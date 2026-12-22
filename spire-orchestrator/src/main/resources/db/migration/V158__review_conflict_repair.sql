-- A conflicting pull request gets no CI run (artyomsv/code-spire#664).
-- Whether the waited head conflicts with its base; NULL until the forge has said.
-- conflicting_since: when this round first found a conflict, kept if it goes away. conflict_read_at: when the read that
-- wrote the answer asked the forge, so an older read never replaces a newer one. merge_unknown_since: when a head without
-- checks was first read while the forge did not know the answer yet.
ALTER TABLE review_checks_wait
    ADD COLUMN conflicting BOOLEAN,
    ADD COLUMN conflicting_since TIMESTAMPTZ,
    ADD COLUMN conflict_read_at TIMESTAMPTZ,
    ADD COLUMN merge_unknown_since TIMESTAMPTZ;

-- A batch that merges the base: the pull request's base branch and its commit when the conflict was read. Its kind is
-- 'conflict', or 'checks' when failed checks are repaired in the same run.
-- 'conflicted' closes a batch whose push conflicts with the base again before any review of it.
ALTER TABLE work_review_fix
    ADD COLUMN base_branch TEXT,
    ADD COLUMN base_tip TEXT,
    DROP CONSTRAINT work_review_fix_target_kind_check,
    ADD CONSTRAINT work_review_fix_target_kind_check CHECK (target_kind IN ('findings', 'checks', 'conflict')),
    ADD CONSTRAINT work_review_fix_base CHECK ((base_branch IS NULL) = (base_tip IS NULL)
        AND (target_kind <> 'conflict' OR base_tip IS NOT NULL) AND (target_kind <> 'findings' OR base_tip IS NULL)),
    DROP CONSTRAINT work_review_fix_state_check,
    ADD CONSTRAINT work_review_fix_state_check
        CHECK (state IN ('fixing', 'done', 'handed', 'ended', 'ci_failed', 'conflicted'));
