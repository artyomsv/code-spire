-- The image registries where the app may save the images that it makes for checks, each with its login
-- (docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md). At most one is selected.
CREATE TABLE image_registry (
    id          UUID PRIMARY KEY,
    -- Lower case, with a port when it has one, without a scheme and without a path (RegistryAddress).
    host        TEXT NOT NULL,
    -- Empty, or with no slash at either end.
    path_prefix TEXT NOT NULL,
    username    TEXT NOT NULL CHECK (btrim(username) <> ''),
    -- EncryptionService ciphertext. Its associated data holds the row, host, path_prefix and username
    -- (ImageRegistryCipher): a change of any of them here makes the secret unreadable.
    secret      TEXT NOT NULL,
    selected    BOOLEAN NOT NULL,
    -- Raised by each save of the row, and not by selecting it.
    revision    BIGINT NOT NULL DEFAULT 1,
    -- The stable subject of the person who saved or selected it, never an email address.
    updated_by  TEXT NOT NULL CHECK (btrim(updated_by) <> ''),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (host, path_prefix)
);

CREATE UNIQUE INDEX image_registry_one_selected ON image_registry (selected) WHERE selected;
