-- Rotate unresolved observations separately from pending delivery.
ALTER TABLE work_delivery_effect ADD COLUMN observed_at timestamptz;
ALTER TABLE work_delivery_effect ADD COLUMN wait_reason text;
-- V185 covers store and host waits. A late push also changes the stopped item's detail.
CREATE TRIGGER work_item_changed_work_delivery_push AFTER UPDATE OF reason ON work_delivery_effect
    FOR EACH ROW WHEN (NEW.reason = 'push_observed_after_stop' AND OLD.reason IS DISTINCT FROM NEW.reason)
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
