ALTER TABLE work_run_effect ADD COLUMN send_claim uuid;
ALTER TABLE work_prepare_effect ADD COLUMN send_claim uuid;
ALTER TABLE work_verify_effect ADD COLUMN send_claim uuid;
