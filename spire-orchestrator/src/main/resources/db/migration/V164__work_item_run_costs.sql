-- Both work-item reads select every generation, including runs without dispatch effects.
CREATE INDEX factory_run_work_item_runs ON factory_run (work_item_id, started_at, run_id)
    WHERE work_item_id IS NOT NULL;

-- No NOTIFY in a spend transaction. Each committed change survives a failed publication.
CREATE TABLE work_cost_change (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    item_id TEXT,
    run_id TEXT,
    CHECK ((item_id IS NULL) <> (run_id IS NULL))
);

-- A reassignment removes the run (and its charges) from one view and adds it to another.
CREATE FUNCTION enqueue_work_run_owners() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' AND OLD.work_item_id IS NOT NULL THEN
        INSERT INTO work_cost_change(item_id) VALUES (OLD.work_item_id);
    END IF;
    IF TG_OP <> 'DELETE' AND NEW.work_item_id IS NOT NULL THEN
        INSERT INTO work_cost_change(item_id) VALUES (NEW.work_item_id);
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER work_item_changed_factory_run AFTER INSERT OR DELETE ON factory_run
    FOR EACH ROW EXECUTE FUNCTION enqueue_work_run_owners();
CREATE TRIGGER work_item_changed_factory_run_update AFTER UPDATE ON factory_run FOR EACH ROW
    WHEN ((OLD.work_item_id, OLD.run_id, OLD.kind, OLD.started_at, OLD.step_index,
           OLD.paid_by, OLD.status, OLD.failure_cause)
          IS DISTINCT FROM (NEW.work_item_id, NEW.run_id, NEW.kind, NEW.started_at, NEW.step_index,
                            NEW.paid_by, NEW.status, NEW.failure_cause))
    EXECUTE FUNCTION enqueue_work_run_owners();

-- Only the live RUN side of each change contributes. PostgreSQL folds repeated item ids on commit.
CREATE FUNCTION enqueue_work_charge_owners() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    previous_run TEXT;
    current_run TEXT;
BEGIN
    IF TG_OP <> 'INSERT' AND OLD.subject_kind = 'RUN' AND OLD.archived_at IS NULL THEN
        previous_run := OLD.subject_id;
    END IF;
    IF TG_OP <> 'DELETE' AND NEW.subject_kind = 'RUN' AND NEW.archived_at IS NULL THEN
        current_run := NEW.subject_id;
    END IF;
    INSERT INTO work_cost_change(run_id)
        SELECT DISTINCT run FROM (VALUES (previous_run), (current_run)) AS changed(run)
        WHERE run IS NOT NULL;
    RETURN NULL;
END;
$$;

CREATE TRIGGER work_item_changed_llm_charge AFTER INSERT OR DELETE ON llm_charge
    FOR EACH ROW EXECUTE FUNCTION enqueue_work_charge_owners();
CREATE TRIGGER work_item_changed_llm_charge_update AFTER UPDATE ON llm_charge FOR EACH ROW
    WHEN ((OLD.subject_kind, OLD.subject_id, OLD.archived_at, OLD.call_ref, OLD.paid_by,
           OLD.cost_millicents, OLD.list_cost_millicents)
          IS DISTINCT FROM
          (NEW.subject_kind, NEW.subject_id, NEW.archived_at, NEW.call_ref, NEW.paid_by,
           NEW.cost_millicents, NEW.list_cost_millicents))
    EXECUTE FUNCTION enqueue_work_charge_owners();
