-- A cancel of a run, kept until the run ends (artyomsv/code-spire#678). A run worker reads the control topic from its own
-- start on, so a cancel that was only sent is lost for a run whose command waits for the next worker. sent_at is null while
-- the broker has not taken the cancel since it was asked for, or since the run was told as started. next_try_at is when it
-- may be sent, and its place in the line: each try moves it, so one that is never taken holds no other back.
CREATE TABLE run_cancel (
    run_id       TEXT        PRIMARY KEY REFERENCES factory_run(run_id) ON DELETE CASCADE,
    reason       TEXT        NOT NULL,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at      TIMESTAMPTZ,
    next_try_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Only a run worker that says so makes this true. False is also "nobody said it", so such a run counts for the /fix caps.
ALTER TABLE factory_run ADD COLUMN cancelled_before_start BOOLEAN NOT NULL DEFAULT false;

-- The one moment after which nobody waits for the check. It is sent with the check, so the run worker has the same one.
-- Null for a check that was sent before this column.
ALTER TABLE work_verify_effect ADD COLUMN expires_at TIMESTAMPTZ;
