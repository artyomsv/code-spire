-- Access checks must advance even when the discovery watermark stays put.
ALTER TABLE work_source ADD COLUMN scan_last_pass_started_at TIMESTAMPTZ;

-- A fresh open observation invalidates concurrent reads without changing workflow history.
CREATE TABLE work_ticket_open_observation (
    work_item_id TEXT PRIMARY KEY REFERENCES work_item(id) ON DELETE CASCADE,
    token UUID NOT NULL
);

DROP TRIGGER work_item_changed_work_source_update ON work_source;
CREATE TRIGGER work_item_changed_work_source_update AFTER UPDATE ON work_source FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_last_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot,titles_refused_at}'::text[]
          IS DISTINCT FROM to_jsonb(NEW) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_last_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot,titles_refused_at}'::text[])
    EXECUTE FUNCTION notify_work_items_changed();
