-- Review quality increment 7c: the API review's verify call is charged under its own kind, VERIFY, so the ledger and
-- the review's cost card show it beside REVIEW and RECONCILE. V42 named this constraint, so it is replaced by name.
ALTER TABLE llm_charge DROP CONSTRAINT llm_charge_kind;

ALTER TABLE llm_charge ADD CONSTRAINT llm_charge_kind
    CHECK (kind IN ('REVIEW', 'RECONCILE', 'FOLLOWUP', 'VERIFY', 'SPEC', 'PLAN', 'BUILD', 'FIX'));
