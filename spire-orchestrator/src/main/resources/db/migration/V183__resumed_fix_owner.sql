-- A resumed land fix has no review batch to exclude a person's /fix while queued.
ALTER TABLE work_item ADD COLUMN resumed_fix_review_id TEXT;
CREATE UNIQUE INDEX work_item_resumed_fix_owner ON work_item(resumed_fix_review_id)
    WHERE resumed_fix_review_id IS NOT NULL;
