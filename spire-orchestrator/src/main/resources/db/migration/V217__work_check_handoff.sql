-- A review attempt can hand failed checks to a person without creating a repair round.
CREATE TABLE work_check_handoff (
    work_item_id TEXT NOT NULL REFERENCES work_item(id) ON DELETE CASCADE,
    generation BIGINT NOT NULL,
    attempt_id UUID NOT NULL,
    repository_id UUID NOT NULL,
    pr_number BIGINT NOT NULL,
    head_commit TEXT NOT NULL,
    checks BYTEA NOT NULL,
    PRIMARY KEY (work_item_id, generation, attempt_id)
);

CREATE TRIGGER work_item_changed_work_check_handoff AFTER INSERT OR UPDATE OR DELETE ON work_check_handoff
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
