-- A replaced build frees the per-phase started slot but may still report spend.
ALTER TABLE work_phase_attempt DROP CONSTRAINT work_phase_attempt_state_check;
ALTER TABLE work_phase_attempt ADD CONSTRAINT work_phase_attempt_state_check
    CHECK (state IN ('started', 'completed', 'superseded'));
