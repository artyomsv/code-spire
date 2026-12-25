-- The work item page says why a delivery waits: its build store is silent, or its publisher could not be made ready
-- (artyomsv/code-spire#676). That wait writes no item event, so the row itself tells the change feed. The page shows these
-- two reasons, in these two states (WorkItemSnapshot), so only a change of that sends a notice: each next try changes the
-- state and nothing on the page.
CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE ON work_delivery_effect FOR EACH ROW
    WHEN ((CASE WHEN OLD.state IN ('pending', 'publishing')
            AND OLD.reason IN ('build_store_unavailable', 'publisher_not_ready') THEN OLD.reason END)
        IS DISTINCT FROM (CASE WHEN NEW.state IN ('pending', 'publishing')
            AND NEW.reason IN ('build_store_unavailable', 'publisher_not_ready') THEN NEW.reason END))
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');

-- Each read of an item asks, for each of its builds, whether its delivery waits. Deliveries are kept, and few are open.
CREATE INDEX work_delivery_open_run ON work_delivery_effect(run_id, generation) WHERE state IN ('pending', 'publishing');
