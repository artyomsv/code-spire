-- Review quality increment 7c: an API review's post obligation while its verify call runs. The saga holds the review's
-- result before it sends VerifyFindings. The first of the answer and the deadline sets winner (and, for the answer,
-- the verified result to post) and leases the row; the row is deleted only after the post was sent. A crash or a
-- failed send leaves the row, and the sweep posts it again when the lease ends, so a lost command, a lost answer or a
-- failed post never leaves a paid review reviewing.
-- generated and post are ReviewGenerated JSON, Tink-encrypted with AAD = review_id: their findings quote the source.
CREATE TABLE review_verify_pending (
    review_id   TEXT        NOT NULL,
    commit_sha  TEXT        NOT NULL,
    run         INTEGER     NOT NULL,
    generated   TEXT        NOT NULL,
    winner      TEXT        CHECK (winner IN ('ANSWER', 'DEADLINE')),
    post        TEXT,
    deadline_at TIMESTAMPTZ NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (review_id, commit_sha, run),
    CHECK ((winner IS NULL) = (post IS NULL))
);

CREATE INDEX review_verify_pending_deadline ON review_verify_pending (deadline_at);
