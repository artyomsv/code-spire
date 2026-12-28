-- The times the factory ran the failed checks of a delivered head again, because no check named a place in the code
-- (artyomsv/code-spire#788). A row is written before the request goes out, so a lost answer counts as a try. The tries are
-- counted for each review attempt of the item: a Recheck by a person starts a new one.
CREATE TABLE work_check_rerun (
    attempt_id   UUID        NOT NULL,
    try          INT         NOT NULL CHECK (try > 0),
    work_item_id TEXT        NOT NULL REFERENCES work_item(id) ON DELETE CASCADE,
    head_commit  TEXT        NOT NULL,
    -- refused: the forge said no for good, so the item goes to a person who can give the right. partly_refused: the same for
    -- some of the CI runs, while another one started.
    state        TEXT        NOT NULL CHECK (state IN ('asked', 'started', 'refused', 'partly_refused')),
    asked_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (attempt_id, try)
);
CREATE INDEX work_check_rerun_item ON work_check_rerun (work_item_id);
