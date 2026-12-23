-- A Recheck may repair the same head again after a base merge that failed or was refused (artyomsv/code-spire#694).
-- The earlier round stays for the item's history, marked superseded, and only one round that is not may hold a head.
ALTER TABLE work_review_fix
    ADD COLUMN superseded BOOLEAN NOT NULL DEFAULT false,
    DROP CONSTRAINT work_review_fix_work_item_id_generation_reviewed_head_key;

CREATE UNIQUE INDEX work_review_fix_head ON work_review_fix (work_item_id, generation, reviewed_head) WHERE NOT superseded;
