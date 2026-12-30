-- A request to read again, never evidence of ticket state. A concurrent open read
-- can remove only the request it saw before contacting the tracker.
CREATE TABLE work_closure_recheck (
    source_id UUID NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
    work_item_id TEXT NOT NULL REFERENCES work_item(id) ON DELETE CASCADE,
    generation BIGINT NOT NULL,
    token UUID NOT NULL,
    PRIMARY KEY (source_id, work_item_id, generation)
);

ALTER TABLE work_scan_candidate ADD COLUMN recheck_token UUID;

-- The other incremental candidates are the existing transient recovery subset.
CREATE INDEX work_item_scan_recovery ON work_item(source_id, reason)
    WHERE workflow_status='awaiting_input' AND NOT left_out;

CREATE FUNCTION discard_closure_recheck() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM work_closure_recheck WHERE source_id=OLD.source_id AND work_item_id=OLD.id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER discard_closure_recheck AFTER UPDATE ON work_item FOR EACH ROW
    WHEN (OLD.generation <> NEW.generation OR OLD.source_id <> NEW.source_id
          OR NEW.left_out AND NOT OLD.left_out
          OR NEW.workflow_status <> OLD.workflow_status
             AND NEW.workflow_status IN ('completed','retired','not_eligible','ignored'))
    EXECUTE FUNCTION discard_closure_recheck();
