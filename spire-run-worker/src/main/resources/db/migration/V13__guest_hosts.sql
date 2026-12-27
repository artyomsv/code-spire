-- A build that a build store has can be checked and published from any Docker host (artyomsv/code-spire#680). What such a
-- host makes for it stays there, and only a worker of that host can remove it.
--
-- work_verify.ran_on: the host whose worker claimed the check. Null: an older worker claimed it, or nothing was started.
-- work_run.published_on: the host whose worker claimed the permit of the last publication. Null: none, or an older worker.
-- work_run.given_back_on: that host once its permit was given back; published_on is null again then. An older worker writes
--   neither, so after its next claim the row names no host, and not the one of the permit before.
-- work_guest: this host may have containers of this build beside the build itself. Written with the claim of a check or a
--   permit, so it is there before the first container, and deleted once they are removed. A table, because the next permit
--   overwrites both, and what the last host left would then be forgotten.
-- run_host.seen_at: the last sign of life of a run worker on this host, by the clock of the database. Null: only an older one
--   has started there. A publication of a host that is alive is never ended by another host.
ALTER TABLE runworker.run_host ADD COLUMN seen_at TIMESTAMPTZ;
ALTER TABLE runworker.work_verify ADD COLUMN ran_on TEXT;
ALTER TABLE runworker.work_run ADD COLUMN published_on TEXT;
ALTER TABLE runworker.work_run ADD COLUMN given_back_on TEXT;

CREATE TABLE runworker.work_guest (
    host TEXT NOT NULL,
    run_id TEXT NOT NULL,
    PRIMARY KEY (host, run_id)
);
