-- The work item page says that a delivery waits for a silent build store (artyomsv/code-spire#676). That wait writes no
-- item event, so the row itself tells the change feed. The page shows this one reason, in these two states
-- (WorkItemSnapshot), so only a change of that sends a notice: each next try changes the state and nothing on the page.
CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE ON work_delivery_effect FOR EACH ROW
    WHEN ((OLD.state IN ('pending', 'publishing') AND OLD.reason IS NOT DISTINCT FROM 'build_store_unavailable')
        IS DISTINCT FROM (NEW.state IN ('pending', 'publishing') AND NEW.reason IS NOT DISTINCT FROM 'build_store_unavailable'))
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');

-- Each read of an item asks, for each of its builds, whether its delivery waits. Deliveries are kept, and few are open.
CREATE INDEX work_delivery_open_run ON work_delivery_effect(run_id, generation) WHERE state IN ('pending', 'publishing');
