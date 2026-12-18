-- Work that can no longer be published is released after a set time (the factory on Kubernetes, step 4).
--
-- released_at: when the kept work of a finished build was removed, or was found gone by a worker of the arm that held it.
-- release_checked_at: when a worker last looked at the row to release it. Rows are taken least recently checked first, so
--   a row whose unit no worker here can find does not keep the rows behind it waiting.
-- start_from_run_id: the run a build starts from, in plain text beside the encrypted command: the work of that run is
--   needed while this one builds.
-- held_by: the runtime arm of the worker that claimed the build. A worker of another arm cannot see the unit and must
--   neither remove it nor call it gone. Until this migration only one arm could hold a build, so every row that exists
--   was held by it.
ALTER TABLE runworker.work_run
    ADD COLUMN released_at TIMESTAMPTZ,
    ADD COLUMN release_checked_at TIMESTAMPTZ,
    ADD COLUMN start_from_run_id TEXT,
    ADD COLUMN held_by TEXT;

UPDATE runworker.work_run SET held_by = 'DOCKER';

CREATE INDEX work_run_releasable ON runworker.work_run(release_checked_at NULLS FIRST, updated_at)
    WHERE state = 'finished' AND NOT release_pending AND released_at IS NULL AND unit_spec IS NOT NULL;

CREATE INDEX work_run_started_from ON runworker.work_run(start_from_run_id) WHERE state = 'building';
