-- A review's post while it is not yet on the forge. The saga keeps the PostComments it sends; CommentsPosted or a
-- terminal failure deletes it. A retryable post failure is retried by sending this post again, not by reviewing the
-- head again: a harness review's run has already answered and is never started a second time for the same round, so
-- a retry from the diff waited for an answer that never came (stukans/monorepo PR 2036, 2026-12-15).
-- One row per review: a later post of the review replaces it, and run_token ties it to the run that sent it.
-- post is PostComments JSON with no forge credential, Tink-encrypted with AAD = review_id: its findings quote the source.
CREATE TABLE review_post_pending (
    review_id  TEXT        PRIMARY KEY,
    commit_sha TEXT        NOT NULL,
    run_token  TEXT        NOT NULL,
    post       TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
