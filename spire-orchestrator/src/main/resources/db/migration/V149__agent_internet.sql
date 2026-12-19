-- What an agent that writes code may open on the internet, per repository
-- (docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md).
--
-- A table of its own, as the land settings are: a build setup needs a harness, a model and a base branch, and a
-- repository that only uses /fix has none. No row, and 'installed', both mean that a run behaves as its deployment does
-- without the setting, so an upgrade changes nothing.
--
-- revision exists only so two operators cannot silently overwrite each other, as in V73.
CREATE TABLE repository_agent_internet (
    repository_id UUID        PRIMARY KEY REFERENCES repository(id) ON DELETE CASCADE,
    revision      BIGINT      NOT NULL DEFAULT 1,
    mode          TEXT        NOT NULL CHECK (mode IN ('installed', 'off', 'hosts', 'open')),
    hosts         TEXT[]      NOT NULL DEFAULT '{}',
    -- The operator who last saved, as the OIDC subject, as in V73.
    updated_by    TEXT        NOT NULL CHECK (btrim(updated_by) <> ''),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((mode = 'hosts') = (cardinality(hosts) > 0))
);

-- The specification and plan screen shows the setting a build would get, so a save refreshes it (V104).
CREATE TRIGGER work_item_changed_repository_agent_internet AFTER INSERT OR DELETE ON repository_agent_internet
    FOR EACH ROW EXECUTE FUNCTION notify_work_items_changed();
CREATE TRIGGER work_item_changed_repository_agent_internet_update AFTER UPDATE ON repository_agent_internet FOR EACH ROW
    WHEN (to_jsonb(OLD) IS DISTINCT FROM to_jsonb(NEW))
    EXECUTE FUNCTION notify_work_items_changed();

-- A run may have two proxies now: the model's way out, and what its agent may open. The same host can be opened by one
-- and refused by the other, so the source is part of the key. unreached: the proxy let the request through and no
-- connection was made. Rows from before are the model's, and were never asked whether they connected.
ALTER TABLE run_egress
    ADD COLUMN source    TEXT    NOT NULL DEFAULT 'model' CHECK (source IN ('model', 'web')),
    ADD COLUMN unreached BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE run_egress DROP CONSTRAINT run_egress_pkey;
ALTER TABLE run_egress ADD PRIMARY KEY (run_id, source, host, port);
