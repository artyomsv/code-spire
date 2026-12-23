-- Where finished builds are kept while they wait: on disk, or in an S3-compatible bucket that an admin sets
-- (docs/DECISIONS.md, ADR-053).
--
-- One row for each place that was ever saved. A row that is no longer selected is retired and keeps its keys: a build
-- that was stored there is to be read from there.
CREATE TABLE build_store (
    id             UUID PRIMARY KEY,
    -- Normal form (StoreLocation): lower-case scheme and host, no default port, no slash at the end.
    endpoint       TEXT NOT NULL,
    region         TEXT NOT NULL,
    bucket         TEXT NOT NULL,
    -- Empty, or with no slash at either end.
    path_prefix    TEXT NOT NULL,
    path_style     BOOLEAN NOT NULL,
    -- EncryptionService ciphertext, one associated data for each key (BuildStoreCipher). It holds the row, the key's name,
    -- endpoint, bucket, path_prefix and path_style: a change of any of them here makes the keys unreadable.
    access_key_enc TEXT NOT NULL,
    secret_key_enc TEXT NOT NULL,
    -- Raised by each save of this row, so a reader can tell that its keys or its region changed.
    revision       INT NOT NULL DEFAULT 1,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    retired_at     TIMESTAMPTZ,
    UNIQUE (endpoint, bucket, path_prefix)
);

-- The one setting: selected_id NULL is disk. Its revision guards every save, also while disk is selected.
CREATE TABLE build_store_selection (
    id          SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    selected_id UUID REFERENCES build_store (id),
    revision    INT NOT NULL DEFAULT 1
);

INSERT INTO build_store_selection DEFAULT VALUES;
