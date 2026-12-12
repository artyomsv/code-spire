-- Automatic restart of failed reviews (docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md).
--
-- One row per review: the restart of its last failed round that may start again. It is the recoverable intent: the sweep
-- moves a due row to 'starting' before it asks the aggregate for a round, and finishes a row a process left there.
-- head_commit and round name the failure. number is which restart of the series this is (1 is the first), and
-- series_since is when the series' first failure was recorded: the maximum and the window are measured from them.
-- starts_waiting is how the new round starts, fixed before the aggregate accepts it, as review_checks_wait.revival_waits:
-- true waits for its checks, false starts at once, NULL before it is fixed.
CREATE TABLE review_restart (
    review_id      TEXT        PRIMARY KEY,
    head_commit    TEXT        NOT NULL,
    round          INT         NOT NULL,
    number         INT         NOT NULL,
    series_since   TIMESTAMPTZ NOT NULL,
    due_at         TIMESTAMPTZ NOT NULL,
    state          TEXT        NOT NULL,
    end_reason     TEXT,
    starts_waiting BOOLEAN,
    CONSTRAINT review_restart_state_known CHECK (state IN ('scheduled', 'starting', 'started', 'ended')),
    CONSTRAINT review_restart_end_reason_known CHECK (
        (state = 'ended') = (end_reason IS NOT NULL)
        AND (end_reason IS NULL OR end_reason IN ('maximum', 'window', 'switched_off', 'cancelled', 'moved_on'))),
    CONSTRAINT review_restart_number_positive CHECK (number > 0)
);

-- The sweep's question, "is anything due?", is asked every 30 seconds; finished rows accumulate.
CREATE INDEX review_restart_due ON review_restart (due_at) WHERE state IN ('scheduled', 'starting');
