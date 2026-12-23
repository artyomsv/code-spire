-- A refused delivery can retain its build. Keep the original encrypted permit on the attempt.
ALTER TABLE work_delivery_effect
    ADD COLUMN parked_fix_id UUID,
    ADD COLUMN parked_available BOOLEAN NOT NULL DEFAULT false,
    ADD CHECK (parked_fix_id IS NULL OR (state='refused' AND permit IS NOT NULL)),
    ADD CHECK (NOT parked_available OR parked_fix_id IS NOT NULL);

CREATE TRIGGER work_item_changed_parked_publication AFTER UPDATE ON work_delivery_effect
    FOR EACH ROW WHEN (OLD.parked_available IS DISTINCT FROM NEW.parked_available
        OR OLD.parked_fix_id IS DISTINCT FROM NEW.parked_fix_id)
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
