-- The permit is spent. The encrypted unit, execution, ready result and permit remain the original ones.
ALTER TABLE runworker.work_run
    DROP CONSTRAINT work_run_state_check,
    ADD CONSTRAINT work_run_state_check CHECK (state IN ('building','ready','publishing','parked','finished')),
    ADD COLUMN parked_result BYTEA,
    ADD COLUMN parked_sent_at TIMESTAMPTZ,
    ADD COLUMN parked_checked_at TIMESTAMPTZ,
    ADD COLUMN checkpoint_lost BOOLEAN NOT NULL DEFAULT false,
    ADD CHECK (state <> 'parked' OR (ready_result IS NOT NULL AND unit_spec IS NOT NULL
        AND permit IS NOT NULL AND permit_id IS NOT NULL AND parked_result IS NOT NULL
        AND final_result IS NULL AND NOT release_pending AND released_at IS NULL));

CREATE INDEX work_run_parked ON runworker.work_run(published_on, parked_checked_at NULLS FIRST)
    WHERE state='parked';
