-- The first scheduled restart for a prompt refusal spends the allowance even if later cancelled.
-- A manual Re-run deletes review_restart, so the originating round lives independently here.
CREATE TABLE review_safety_restart (
    review_id   TEXT NOT NULL,
    head_commit TEXT NOT NULL,
    round       INT  NOT NULL,
    PRIMARY KEY (review_id, head_commit)
);
