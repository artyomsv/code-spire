-- A check names the run worker that owns it (artyomsv/code-spire#677). Until now a worker ended every running check that
-- it did not know, so of two workers each one ended the checks of the other.
--
-- owner_id: the process that runs the check, as in run_lease. Null: an older worker claimed it, or its owner stopped and
--   gave it up.
-- owner_seen_at: the last sign of life of that owner. Its heartbeat moves it, and '-infinity' says that the owner gave the
--   check up. A row with no value is judged by created_at.
-- removal_began_at: when a next user of the held build began to remove the check while it ran. The check may run in another
--   worker, and an exit code of a kill then says nothing of the code.
ALTER TABLE runworker.work_verify
    ADD COLUMN owner_id TEXT,
    ADD COLUMN owner_seen_at TIMESTAMPTZ,
    ADD COLUMN removal_began_at TIMESTAMPTZ;
