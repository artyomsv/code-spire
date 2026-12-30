-- V211 covers scheduling and acknowledgement. Dispatch assigns a run ID and changes
-- state independently of the item revision, so an open detail page also needs these.
CREATE TRIGGER work_item_changed_draft_history
    AFTER INSERT OR DELETE OR UPDATE OF state, run_id, retry_of, failure_cause, failure_transient
    ON work_prepare_effect
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');

-- A superseded attempt cannot advertise a pending retry.
CREATE TRIGGER work_item_changed_phase_attempt
    AFTER INSERT OR DELETE OR UPDATE OF state, generation, phase ON work_phase_attempt
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
