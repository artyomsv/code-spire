-- V158 pinned only conflicts, including batches that also repaired checks.
-- A clean check repair can now pin a base without gaining the conflict retry allowance.
ALTER TABLE work_review_fix ADD COLUMN repairs_conflict BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE work_review_fix SET repairs_conflict = TRUE WHERE base_tip IS NOT NULL;
ALTER TABLE work_review_fix ADD CONSTRAINT work_review_fix_conflict_target CHECK (
    (NOT repairs_conflict OR base_tip IS NOT NULL) AND (target_kind <> 'conflict' OR repairs_conflict)
);
