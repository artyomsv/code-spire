-- The work item page says that a delivery waits for a silent build store (artyomsv/code-spire#676). That wait writes no
-- item event, so the row itself tells the change feed. not_before moves with every try and is not shown.
CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE ON work_delivery_effect FOR EACH ROW
    WHEN ((OLD.state, OLD.reason) IS DISTINCT FROM (NEW.state, NEW.reason))
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
