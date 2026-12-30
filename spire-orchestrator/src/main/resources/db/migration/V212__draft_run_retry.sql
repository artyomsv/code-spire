-- A live schedule belongs to the completed effect. A start permanently records its
-- predecessor independently of retry_of (artifact validation). No historical replay.
ALTER TABLE work_prepare_effect
    ADD COLUMN retry_revision BIGINT,
    ADD COLUMN retry_at TIMESTAMPTZ,
    ADD COLUMN retry_ordinal SMALLINT,
    ADD COLUMN transient_of UUID UNIQUE REFERENCES work_prepare_effect(attempt_id),
    ADD CONSTRAINT draft_schedule CHECK (
        num_nonnulls(retry_revision, retry_at, retry_ordinal) IN (0, 3)
        AND retry_ordinal BETWEEN 1 AND 2);
CREATE UNIQUE INDEX draft_waiting_item ON work_prepare_effect(work_item_id) WHERE retry_at IS NOT NULL;
CREATE INDEX draft_due ON work_prepare_effect(retry_at) WHERE retry_at IS NOT NULL;

CREATE TRIGGER work_item_changed_draft_retry
    AFTER UPDATE OF retry_revision, retry_at, retry_ordinal, transient_of, result_processed ON work_prepare_effect
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
