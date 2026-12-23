-- A finished build can be kept in a build store instead of on this arm's disk (artyomsv/code-spire#674).
--
-- build_store: every store this worker was told of, with its keys. The connection is encrypted. A higher revision is
--   newer. When the orchestrator says that the store was deleted, the keys go and the row stays with deleted_at: a command
--   that was sent before the delete can arrive after it, and must not bring the keys back.
CREATE TABLE runworker.build_store (
    id UUID PRIMARY KEY,
    revision BIGINT NOT NULL CHECK (revision > 0),
    connection BYTEA,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CONSTRAINT build_store_keys CHECK ((deleted_at IS NULL) = (connection IS NOT NULL))
);

-- work_publication_declined: permits that were not taken because the build store gave no answer. The orchestrator takes
--   such a permit back, so a second copy of it must not publish. reported_at is when the broker had the report.
CREATE TABLE runworker.work_publication_declined (
    attempt_id UUID NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    run_id TEXT NOT NULL,
    reported_at TIMESTAMPTZ,
    PRIMARY KEY (attempt_id, issued_at)
);

CREATE INDEX work_publication_declined_owed ON runworker.work_publication_declined(issued_at) WHERE reported_at IS NULL;

-- store_id, object_key, data_key: written with the claim, before anything exists, so an object that was uploaded always
--   has a row that names it. data_key is encrypted. No foreign key: a deleted store must not take a build's row away.
-- stored_at, stored_bytes: the store confirmed the object with this size. Only then is it read.
-- handoff_dropped_at: the build's disk was removed because the object holds the build.
-- object_checked_at: when a worker last tried to delete the object. The least recently tried goes first, so objects that
--   cannot be deleted do not hold up the others.
-- object_deleted_at: the object is gone. released_at is about the disk and is written without waiting for this.
ALTER TABLE runworker.work_run
    ADD COLUMN store_id UUID,
    ADD COLUMN object_key TEXT,
    ADD COLUMN data_key BYTEA,
    ADD COLUMN stored_at TIMESTAMPTZ,
    ADD COLUMN stored_bytes BIGINT CHECK (stored_bytes >= 0),
    ADD COLUMN handoff_dropped_at TIMESTAMPTZ,
    ADD COLUMN object_checked_at TIMESTAMPTZ,
    ADD COLUMN object_deleted_at TIMESTAMPTZ,
    ADD CONSTRAINT work_run_object_named CHECK (
        (store_id IS NULL AND object_key IS NULL AND data_key IS NULL)
        OR (store_id IS NOT NULL AND object_key IS NOT NULL AND data_key IS NOT NULL)),
    ADD CONSTRAINT work_run_object_stored CHECK (
        (stored_at IS NULL AND stored_bytes IS NULL)
        OR (store_id IS NOT NULL AND stored_at IS NOT NULL AND stored_bytes IS NOT NULL)),
    -- The disk is the only copy until the store confirmed the object.
    ADD CONSTRAINT work_run_disk_dropped CHECK (handoff_dropped_at IS NULL OR stored_at IS NOT NULL);

CREATE INDEX work_run_object_owed ON runworker.work_run(object_checked_at NULLS FIRST, released_at)
    WHERE store_id IS NOT NULL AND released_at IS NOT NULL AND object_deleted_at IS NULL;

CREATE INDEX work_run_disk_owed ON runworker.work_run(release_checked_at NULLS FIRST)
    WHERE stored_at IS NOT NULL AND handoff_dropped_at IS NULL AND state = 'ready';
