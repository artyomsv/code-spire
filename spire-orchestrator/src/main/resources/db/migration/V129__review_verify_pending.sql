-- Review quality increment 7c: an API review's result is held here while its verify call runs. The answer and the
-- deadline sweep each DELETE the row, and only the one whose DELETE returns it posts the review, so a lost verify
-- command or answer posts the review unverified after the deadline instead of leaving it reviewing.
-- generated is the ReviewGenerated as JSON, Tink-encrypted with AAD = review_id: its findings quote the source.
CREATE TABLE review_verify_pending (
    review_id   TEXT        NOT NULL,
    commit_sha  TEXT        NOT NULL,
    run         INTEGER     NOT NULL,
    generated   TEXT        NOT NULL,
    deadline_at TIMESTAMPTZ NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (review_id, commit_sha, run)
);

CREATE INDEX review_verify_pending_deadline ON review_verify_pending (deadline_at);
