-- Work that waits for the host that has its build, while that host takes no work (artyomsv/code-spire#680). It only adds
-- columns, so an older orchestrator works on it and waits without an end.

-- Since when no run worker that takes builds can read the build of this waiting row, while another one takes builds. Null when
-- the row does not wait for a host. The limit counts from here (WorkHostWait), not from the age of the row: the time in the
-- line is not the host's.
ALTER TABLE work_run_effect ADD COLUMN waits_for_host_since TIMESTAMPTZ;
ALTER TABLE work_verify_effect ADD COLUMN waits_for_host_since TIMESTAMPTZ;

-- When a run worker gave this work back last. While no run worker reports its status nobody knows the right host, so the row
-- is sent again only after a minute.
ALTER TABLE work_run_effect ADD COLUMN given_back_at TIMESTAMPTZ;
ALTER TABLE work_verify_effect ADD COLUMN given_back_at TIMESTAMPTZ;

-- V182 again, with a third reason that the item page shows: the host of the build is away.
DROP TRIGGER work_item_changed_work_delivery_effect_update ON work_delivery_effect;
CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE ON work_delivery_effect FOR EACH ROW
    WHEN ((CASE WHEN OLD.state IN ('pending', 'publishing')
            AND OLD.reason IN ('build_store_unavailable', 'publisher_not_ready', 'build_host_away') THEN OLD.reason END)
        IS DISTINCT FROM (CASE WHEN NEW.state IN ('pending', 'publishing')
            AND NEW.reason IN ('build_store_unavailable', 'publisher_not_ready', 'build_host_away') THEN NEW.reason END))
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
