-- Forge API usage: how many requests each account of the deployment sent to a forge API (GitHub today), of which
-- type, and what the forge last said about each account's rate limit
-- (docs/superpowers/specs/2026-12-19-github-request-monitoring-design.md).
--
-- A source is the account the forge counts against: 'scm|<api host>|<forge user id>',
-- 'context|<api host>|<context provider id>', or 'unidentified|<api host>'. No table here holds a token, a
-- repository, a branch or a path: path_template has the names replaced by '{}' (GitHubPathTemplate says which
-- segments are names by their position; a later part of a ref with a slash is kept only when it is itself one of
-- the known API words).

-- One row per service instance, window and request type. A message delivered twice writes the same key again and
-- replaces the row, so it counts once. Read as sums over instances and windows.
CREATE TABLE forge_api_usage (
    instance_id   TEXT        NOT NULL,
    window_start  TIMESTAMPTZ NOT NULL,
    source        TEXT        NOT NULL,
    method        TEXT        NOT NULL,
    path_template TEXT        NOT NULL,
    status_class  TEXT        NOT NULL,
    calls         BIGINT      NOT NULL CHECK (calls >= 0),
    limited_calls BIGINT      NOT NULL CHECK (limited_calls >= 0),
    PRIMARY KEY (instance_id, window_start, source, method, path_template, status_class)
);

-- The period reads and the 90-day sweep both go by time.
CREATE INDEX forge_api_usage_window ON forge_api_usage (window_start);

-- The forge's own numbers for one bucket of one account. Never added up: the newest observation wins.
CREATE TABLE forge_api_limit (
    source      TEXT        NOT NULL,
    resource    TEXT        NOT NULL,
    limit_value BIGINT      NOT NULL,
    remaining   BIGINT      NOT NULL,
    used        BIGINT      NOT NULL,
    reset_at    TIMESTAMPTZ NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (source, resource)
);

-- The newest request the forge refused for a limit, per account and bucket. resource is 'unknown' for a secondary
-- limit, which names no bucket and has no reset time.
CREATE TABLE forge_api_refusal (
    source              TEXT        NOT NULL,
    resource            TEXT        NOT NULL,
    refused_at          TIMESTAMPTZ NOT NULL,
    retry_after_seconds INTEGER,
    reset_at            TIMESTAMPTZ,
    PRIMARY KEY (source, resource)
);
