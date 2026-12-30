-- The gate can turn green before the workflows finish. Older claims only have the live gate to go by.
ALTER TABLE work_check_rerun ADD COLUMN run_ids TEXT[] NOT NULL DEFAULT '{}';
