-- Drain existing writers before taking the backfill snapshot. Flyway holds these
-- locks until the interval rows and all five triggers commit together.
LOCK TABLE work_item, work_item_gate, work_phase_attempt, work_delivery_effect, factory_run
    IN SHARE ROW EXCLUSIVE MODE;

-- A run or delivery can outlive the attempt and change state without an aggregate event.
CREATE VIEW work_pollable AS
SELECT w.id, w.revision, w.generation FROM work_item w
WHERE w.workflow_status NOT IN ('retired','completed') AND
    (w.workflow_status <> 'not_eligible' OR w.slot_reserved OR w.phase IN ('review','land')
     OR EXISTS (SELECT FROM work_item_gate g
                WHERE g.work_item_id=w.id AND g.generation=w.generation AND g.state='OPEN')
     OR EXISTS (SELECT FROM work_phase_attempt a
                WHERE a.work_item_id=w.id AND a.generation=w.generation AND a.state='started')
     OR EXISTS (SELECT FROM work_delivery_effect d
                WHERE d.work_item_id=w.id AND d.generation=w.generation AND d.state <> 'refused')
     OR EXISTS (SELECT FROM work_phase_attempt a JOIN factory_run r ON a.id=r.work_phase_attempt_id
                WHERE a.work_item_id=w.id AND a.generation=w.generation
                  AND r.status IN ('queued','running','dispatch_uncertain','awaiting_delivery')));

CREATE TABLE work_activity_interval (
    work_item_id TEXT PRIMARY KEY REFERENCES work_item(id) ON DELETE CASCADE,
    token UUID NOT NULL DEFAULT gen_random_uuid(),
    started_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    legacy_revision BIGINT
);

-- Freeze the history boundary for already active items. Include outstanding work whose
-- start may precede the last refusal. Never use the upgrade time as the comment cutoff.
INSERT INTO work_activity_interval(work_item_id, started_at, legacy_revision)
SELECT p.id, least(w.updated_at,
    (SELECT min(r.started_at) FROM work_phase_attempt a JOIN factory_run r ON a.id=r.work_phase_attempt_id
     WHERE a.work_item_id=p.id AND a.generation=p.generation AND r.ended_at IS NULL),
    (SELECT min(d.created_at) FROM work_delivery_effect d
     WHERE d.work_item_id=p.id AND d.generation=p.generation AND d.state <> 'refused')), p.revision
FROM work_pollable p JOIN work_item w ON w.id=p.id;

-- Defer until all projections agree so replacing an attempt with a gate in one
-- transaction cannot introduce an artificial idle gap.
CREATE FUNCTION refresh_work_activity_interval() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    item TEXT;
BEGIN
    IF TG_TABLE_NAME='work_item' THEN
        item := NEW.id;
    ELSIF TG_TABLE_NAME='factory_run' THEN
        SELECT work_item_id INTO item FROM work_phase_attempt
        WHERE id=coalesce(NEW.work_phase_attempt_id, OLD.work_phase_attempt_id);
    ELSE
        item := coalesce(NEW.work_item_id, OLD.work_item_id);
    END IF;
    IF item IS NULL THEN RETURN NULL; END IF;
    PERFORM 1 FROM work_item WHERE id=item FOR NO KEY UPDATE;
    IF EXISTS (SELECT FROM work_pollable WHERE id=item) THEN
        INSERT INTO work_activity_interval(work_item_id) VALUES (item) ON CONFLICT DO NOTHING;
    ELSE
        DELETE FROM work_activity_interval WHERE work_item_id=item;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER activity_item AFTER INSERT OR UPDATE OF workflow_status,phase,generation,slot_reserved ON work_item
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refresh_work_activity_interval();
CREATE CONSTRAINT TRIGGER activity_gate AFTER INSERT OR UPDATE OF state,generation OR DELETE ON work_item_gate
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refresh_work_activity_interval();
CREATE CONSTRAINT TRIGGER activity_attempt AFTER INSERT OR UPDATE OF state,generation OR DELETE ON work_phase_attempt
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refresh_work_activity_interval();
CREATE CONSTRAINT TRIGGER activity_delivery AFTER INSERT OR UPDATE OF state,generation OR DELETE ON work_delivery_effect
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refresh_work_activity_interval();
CREATE CONSTRAINT TRIGGER activity_run AFTER INSERT OR UPDATE OF status,work_phase_attempt_id OR DELETE ON factory_run
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refresh_work_activity_interval();
