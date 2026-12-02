-- What a seat's tokens would have cost on an API key, beside the charge and never inside it. cost_millicents stays the
-- asserted zero: the caps, the attention rows and every real total read that column, and a seat's list price is money
-- nobody pays. paid_by is its own column because an unmetered self-hosted model charges zero too, and is not a seat.
ALTER TABLE llm_charge ADD COLUMN paid_by VARCHAR(16);
ALTER TABLE llm_charge ADD COLUMN list_cost_millicents BIGINT;
ALTER TABLE llm_charge ADD CONSTRAINT llm_charge_paid_by_known CHECK (paid_by IS NULL OR paid_by = 'SUBSCRIPTION');
ALTER TABLE llm_charge ADD CONSTRAINT llm_charge_list_cost_is_a_seats
    CHECK (list_cost_millicents IS NULL OR (paid_by IS NOT NULL AND list_cost_millicents >= 0));

-- Charges written before this column: the run recorded how it paid (V84). A run's charge names the run; a review run's
-- charge names its review's call (CallRefs.of). SeatListCostBackfill prices them, because rates live outside SQL.
UPDATE llm_charge c SET paid_by = 'SUBSCRIPTION'
  FROM factory_run r
 WHERE r.paid_by = 'SUBSCRIPTION' AND c.subject_kind = 'RUN' AND c.subject_id = r.run_id;
UPDATE llm_charge c SET paid_by = 'SUBSCRIPTION'
  FROM factory_run r
 WHERE r.paid_by = 'SUBSCRIPTION' AND r.review_call_slot IS NOT NULL AND c.subject_kind = 'REVIEW'
   AND c.call_ref = r.review_id || '|' || r.review_call_slot || '|' || r.kind;
