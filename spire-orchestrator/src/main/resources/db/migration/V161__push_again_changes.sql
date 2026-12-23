-- A manual fix or a change to the pull request can withdraw an offer without an item event.
CREATE FUNCTION notify_parked_repair() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    item TEXT;
    review_key TEXT;
    run_key TEXT;
BEGIN
    review_key := COALESCE(NEW.review_id, OLD.review_id);
    IF TG_TABLE_NAME = 'factory_run' THEN
        run_key := COALESCE(NEW.run_id, OLD.run_id);
    END IF;
    FOR item IN SELECT d.work_item_id FROM work_delivery_effect d
                JOIN work_review_fix f ON f.fix_id=d.parked_fix_id
                WHERE d.parked_available AND (f.review_id=review_key OR d.run_id=run_key)
    LOOP
        PERFORM pg_notify('work_item_changed', item);
    END LOOP;
    RETURN NULL;
END;
$$;

CREATE INDEX work_delivery_available ON work_delivery_effect(parked_fix_id) WHERE parked_available;
CREATE TRIGGER work_item_changed_repair_run AFTER INSERT OR DELETE OR UPDATE OF status ON factory_run
    FOR EACH ROW EXECUTE FUNCTION notify_parked_repair();
CREATE TRIGGER work_item_changed_repair_review AFTER INSERT OR DELETE OR UPDATE OF pr_state,source_branch,repository_id ON review_status
    FOR EACH ROW EXECUTE FUNCTION notify_parked_repair();
