-- V112 has already read pending plaintext. Mark every retained row as legacy,
-- keeping the legacy default for rolling upgrades during this release.
ALTER TABLE dlq_entry
    ADD COLUMN payload_encrypted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN review_id TEXT,
    ADD COLUMN thread_ref TEXT,
    ADD COLUMN comment_id TEXT;

CREATE INDEX dlq_entry_legacy_idx ON dlq_entry (id) WHERE payload_encrypted IS FALSE;
