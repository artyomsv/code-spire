-- Whether /fix may start a run on a repository (artyomsv/code-spire#625). An administrator sets it on the repository's
-- Factory tab. A /fix runs on the repository's build setup: its harness, model, thinking level and payment.
--
-- A table of its own, as the internet and land settings are: the switch may be on before the build setup exists, and the
-- screen then says what is missing. No row means off, which is what a deployment that never named a harness for /fix had.
-- The rows of an upgrade are not written here: only the orchestrator knows whether SPIRE_FACTORY_FIX_HARNESS and
-- SPIRE_FACTORY_FIX_MODEL were set (FixSwitchUpgrade).
--
-- revision exists only so two operators cannot silently overwrite each other, as in V73.
CREATE TABLE repository_fix_settings (
    repository_id UUID        PRIMARY KEY REFERENCES repository(id) ON DELETE CASCADE,
    revision      BIGINT      NOT NULL DEFAULT 1,
    enabled       BOOLEAN     NOT NULL,
    -- The operator who last saved, as the OIDC subject, as in V73; 'upgrade' for a row the upgrade wrote.
    updated_by    TEXT        NOT NULL CHECK (btrim(updated_by) <> ''),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
