-- Only an explicit Recheck may retire a handed round. Keep its identity and evidence.
ALTER TABLE work_review_fix
    ADD COLUMN superseded BOOLEAN NOT NULL DEFAULT false,
    ADD CHECK (NOT superseded OR (state='handed' AND fixed_head IS NULL)),
    DROP CONSTRAINT work_review_fix_work_item_id_generation_reviewed_head_key;

CREATE UNIQUE INDEX work_review_fix_current_head
    ON work_review_fix (work_item_id, generation, reviewed_head) WHERE NOT superseded;
