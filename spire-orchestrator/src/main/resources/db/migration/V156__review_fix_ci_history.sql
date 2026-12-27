-- The target kind describes the input to the batch. Either kind of push can fail CI.
ALTER TABLE work_review_fix
    ADD COLUMN target_kind TEXT NOT NULL DEFAULT 'findings' CHECK (target_kind IN ('findings', 'checks')),
    DROP CONSTRAINT work_review_fix_state_check,
    ADD CONSTRAINT work_review_fix_state_check CHECK (state IN ('fixing', 'done', 'handed', 'ended', 'ci_failed')),
    ADD CONSTRAINT work_review_fix_ci_push CHECK (state <> 'ci_failed' OR
        (fixed_head IS NOT NULL AND fixed_head <> reviewed_head AND still_open IS NULL));
