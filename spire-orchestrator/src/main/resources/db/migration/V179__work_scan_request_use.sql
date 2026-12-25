-- A tracker scan reads what changed and not every ticket every time (artyomsv/code-spire#638).

-- One pass over a source's list. scan_pass_*: the pass in progress. scan_watermark: the start of the last pass that read
-- everything it had to; scan_full_at: the start of the last such pass that listed every open ticket. A basis names the
-- policy, account and allowlist a time was measured under, so a change of one of them is followed by a full pass.
ALTER TABLE work_source
    ADD COLUMN scan_pass_started_at TIMESTAMPTZ,
    ADD COLUMN scan_pass_since      TIMESTAMPTZ,
    ADD COLUMN scan_pass_basis      TEXT,
    ADD COLUMN scan_incomplete      BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN scan_watermark       TIMESTAMPTZ,
    ADD COLUMN scan_watermark_basis TEXT,
    ADD COLUMN scan_full_at         TIMESTAMPTZ,
    -- When a person last asked for a pass over every open ticket; the complete one that begins after it clears this.
    ADD COLUMN scan_full_requested_at TIMESTAMPTZ,
    -- No scan of this source before this time: its request budget is spent, or its forge limits the account.
    ADD COLUMN scan_resume_at       TIMESTAMPTZ,
    ADD COLUMN scan_spent           INT NOT NULL DEFAULT 0,
    ADD COLUMN scan_spent_since     TIMESTAMPTZ,
    -- The bot account that the wait and the budget were measured for. Another one starts without them.
    ADD COLUMN scan_bot             TEXT;

-- failures: reads of this ticket that failed. It goes behind the other tickets, and after a bound it leaves the pass.
-- stopped: no list named it; a failed read stopped its item. Such a ticket never holds the time of the pass.
ALTER TABLE work_scan_candidate
    ADD COLUMN failures INT NOT NULL DEFAULT 0,
    ADD COLUMN stopped  BOOLEAN NOT NULL DEFAULT false;

-- An item of a ticket that never carried a factory label, made before a label was needed. The lists leave it out; its
-- history stays, and the next decision about the ticket brings it back.
ALTER TABLE work_item ADD COLUMN left_out BOOLEAN NOT NULL DEFAULT false;

-- A read that the forge's rate limit refused waits for the reset. It is not a try, so a row can have none.
ALTER TABLE work_item_preparation_attempt DROP CONSTRAINT work_item_preparation_attempt_attempts_check;
ALTER TABLE work_item_preparation_attempt
    ADD CONSTRAINT work_item_preparation_attempt_attempts_check CHECK (attempts >= 0),
    ADD COLUMN waits INT NOT NULL DEFAULT 0;
ALTER TABLE work_prepare_effect ADD COLUMN waits INT NOT NULL DEFAULT 0;

-- V104's trigger, with the new scan bookkeeping left out: the scanner writes it every 30 seconds per source.
DROP TRIGGER work_item_changed_work_source_update ON work_source;
CREATE TRIGGER work_item_changed_work_source_update AFTER UPDATE ON work_source FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot}'::text[]
          IS DISTINCT FROM to_jsonb(NEW) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot}'::text[])
    EXECUTE FUNCTION notify_work_items_changed();
