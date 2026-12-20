-- A protected-path decision waits for an explicit operator action. NULL is outside the expiry sweep.
ALTER TABLE work_item_gate ALTER COLUMN expires_at DROP NOT NULL;
