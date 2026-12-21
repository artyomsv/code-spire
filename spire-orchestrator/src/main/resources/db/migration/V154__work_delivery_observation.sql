-- Rotate unresolved observations separately from pending delivery.
ALTER TABLE work_delivery_effect ADD COLUMN observed_at timestamptz;
CREATE TRIGGER work_item_changed_work_delivery_effect AFTER INSERT OR DELETE ON work_delivery_effect
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE OF reason ON work_delivery_effect
    FOR EACH ROW WHEN (OLD.reason IS DISTINCT FROM NEW.reason)
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
