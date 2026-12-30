-- V112 has already read pending plaintext. Mark every retained row as legacy,
-- then require each writer to declare its format explicitly.
ALTER TABLE dlq_entry
    ADD COLUMN payload_encrypted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN review_id TEXT,
    ADD COLUMN thread_ref TEXT,
    ADD COLUMN comment_id TEXT;

ALTER TABLE dlq_entry ALTER COLUMN payload_encrypted DROP DEFAULT;
