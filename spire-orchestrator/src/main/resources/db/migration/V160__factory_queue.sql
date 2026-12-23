-- Factory work waits in the database until a run worker has a free slot (artyomsv/code-spire#671).

-- The last status of each run worker process (cs.run-worker-status). seen_at is this database's clock. An empty table
-- means that no worker ever reported: then nothing is held back, so an older run worker goes on as before.
CREATE TABLE run_worker (
    worker_id   TEXT        PRIMARY KEY,
    arm         TEXT        NOT NULL,
    build_slots INT         NOT NULL CHECK (build_slots >= 0),
    -- The worker's own count of its statuses: a row takes a newer one only, so a record read twice changes nothing.
    sequence    BIGINT      NOT NULL,
    seen_at     TIMESTAMPTZ NOT NULL
);

-- When the check was claimed for its send. Its time limit counts from here, never from the wait before it. Null on a
-- row that was never claimed, and on one claimed before this migration, which counts from created_at.
ALTER TABLE work_verify_effect ADD COLUMN sent_at TIMESTAMPTZ;

-- The time limit that was sent with it: the smaller of the preparation's and what the item had left. Null as sent_at is;
-- such a row counts with the preparation's limit.
ALTER TABLE work_verify_effect ADD COLUMN sent_limit_seconds BIGINT;

-- False for a check with no commands: it is answered without a run worker, so it takes no slot and has no place in the
-- order. A row from before this migration says true and is answered all the same.
ALTER TABLE work_verify_effect ADD COLUMN needs_slot BOOLEAN NOT NULL DEFAULT true;

-- When a person dismissed the bell's row about a run past the slot limit. Not attention_ack_at: that one dismisses a
-- refused push, and a run can refuse one after its slot row was dismissed.
ALTER TABLE factory_run ADD COLUMN slot_ack_at TIMESTAMPTZ;

-- The checks that hold a slot, read by every claim.
CREATE INDEX work_verify_in_use ON work_verify_effect (work_item_id) WHERE state IN ('sent', 'uncertain');
