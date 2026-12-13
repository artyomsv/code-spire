-- The reviews list reads the newest model each payer paid for (ReviewSummarySql). No index told the payers apart, so a
-- review whose API key paid once, long before thousands of seat lines, had all of them read to find that one charge.
-- One partial index per payer, in the order of the lookup, so it stops at its first row.
CREATE INDEX llm_charge_review_api_newest_idx ON llm_charge (subject_id, priced_at DESC, id DESC)
    WHERE subject_kind = 'REVIEW' AND archived_at IS NULL AND paid_by IS NULL;

CREATE INDEX llm_charge_review_seat_newest_idx ON llm_charge (subject_id, priced_at DESC, id DESC)
    WHERE subject_kind = 'REVIEW' AND archived_at IS NULL AND paid_by IS NOT NULL;
