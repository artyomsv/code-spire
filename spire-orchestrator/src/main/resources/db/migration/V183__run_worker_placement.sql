-- Which run worker has which command (artyomsv/code-spire#679). The orchestrator counts the slots of each worker apart, and
-- sends a command to a worker that is free. It only adds, so an older orchestrator works on it.

-- The partitions of cs.run-commands that the worker reads. Null: an older worker does not say. Empty: it reads none.
ALTER TABLE run_worker ADD COLUMN partitions INTEGER[];
-- True after the last status of a worker that stopped. A worker in a drain says 0 slots too, and still works.
ALTER TABLE run_worker ADD COLUMN is_stopped BOOLEAN NOT NULL DEFAULT false;

-- What each worker said that it holds. A row stays when the id leaves the list: without it a finished run would look like one
-- that no worker took yet. The rows of a worker that goes silent stay held, and that is what shows a lost run.
CREATE TABLE run_worker_hold (
    worker_id TEXT        NOT NULL REFERENCES run_worker (worker_id) ON DELETE CASCADE,
    -- A run id, or the attempt id of a check.
    hold_id   TEXT        NOT NULL,
    is_held   BOOLEAN     NOT NULL,
    -- When it was listed last, or when it left the list.
    seen_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (worker_id, hold_id)
);
CREATE INDEX run_worker_hold_id ON run_worker_hold (hold_id);

-- The partition of cs.run-commands that the command was sent to. The slots count the command for the worker that reads this
-- partition now, which is not the chosen one any more after a rebalance. Null: it went by its key.
ALTER TABLE factory_run ADD COLUMN dispatched_partition INTEGER;
ALTER TABLE work_verify_effect ADD COLUMN dispatched_partition INTEGER;
-- The worker that was chosen, for a person who looks: nothing counts by it. Null: none was. No foreign key, because a
-- worker is forgotten after a day.
ALTER TABLE factory_run ADD COLUMN dispatched_to TEXT;
ALTER TABLE work_verify_effect ADD COLUMN dispatched_to TEXT;
