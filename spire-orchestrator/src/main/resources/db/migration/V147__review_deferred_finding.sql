-- The new findings a round did not post (severity ladder,
-- docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md section 4): they do not hold the pull
-- request, and the review page shows them. Apart from review_finding on purpose: nothing counts them as open, nothing
-- reconciles them, and learned memory does not read them.
CREATE TABLE review_deferred_finding (
    id          BIGSERIAL    PRIMARY KEY,
    review_id   VARCHAR(512) NOT NULL,
    -- The run number, as in review_finding: a redelivery replaces its own round.
    round       INT          NOT NULL,
    commit_sha  VARCHAR(64)  NOT NULL DEFAULT '',
    path        TEXT         NOT NULL,
    start_line  INT          NOT NULL,
    end_line    INT          NOT NULL,
    severity    VARCHAR(16)  NOT NULL,
    category    VARCHAR(32),
    message     TEXT,                                     -- Tink-encrypted, AAD = review_id
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX review_deferred_finding_review ON review_deferred_finding (review_id, round);
