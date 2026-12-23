-- V162 already restricts uniqueness to the current batch. Keep delivered rounds ineligible for replacement.
ALTER TABLE work_review_fix
    ADD CHECK (NOT superseded OR (state='handed' AND fixed_head IS NULL));
