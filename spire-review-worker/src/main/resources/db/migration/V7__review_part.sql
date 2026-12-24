-- Survives clearing a head's ordinary comment claims on Re-run.
CREATE TABLE review_part (
    review_id text NOT NULL,
    head text NOT NULL,
    run_token text NOT NULL,
    part integer NOT NULL,
    receipt text NOT NULL,
    PRIMARY KEY (review_id, head, run_token, part)
);
