-- Where a sign-in's unit has got to, and when its owning run worker last said so (M5 sign-in progress).
--
-- step is the last step the owner reported, never moved backwards; step_at is when it last changed. heartbeat_at is
-- the orchestrator's own clock on receipt of any report, never the worker's. A row with a heartbeat that goes quiet
-- is ended as worker_lost; a row with none (an older worker) keeps today's rules. cancel_sent_at is when the broker
-- took the Cancel for a worker_lost row: while it is null, each pass sends the Cancel again, for as long as a unit
-- could still be left (30 minutes). Nullable only, so an orchestrator from before this migration keeps working
-- against the new schema during a roll.
ALTER TABLE harness_sign_in
    ADD COLUMN step           TEXT,
    ADD COLUMN step_at        TIMESTAMPTZ,
    ADD COLUMN heartbeat_at   TIMESTAMPTZ,
    ADD COLUMN cancel_sent_at TIMESTAMPTZ;
