-- A pull can serve several deliveries. Its random id only identifies that generation of work.
CREATE TABLE runworker.publisher_image_pull (
    run_id TEXT NOT NULL REFERENCES runworker.work_run(run_id) ON DELETE CASCADE,
    attempt_id UUID NOT NULL,
    image_hash BYTEA NOT NULL,
    pull_id UUID NOT NULL,
    deadline TIMESTAMPTZ NOT NULL,
    failure TEXT CHECK (failure IN ('PULL_FAILED','TIMED_OUT','STILL_MISSING','INSPECTION_FAILED','INTERRUPTED')),
    PRIMARY KEY (run_id, attempt_id, image_hash)
);
CREATE INDEX publisher_image_waiters ON runworker.publisher_image_pull(pull_id) WHERE failure IS NULL;

-- A refused claim changes nothing. A successful replacement retires only the other deliveries.
CREATE FUNCTION runworker.retire_image_pulls() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM runworker.publisher_image_pull
        WHERE run_id = NEW.run_id AND (NEW.state IN ('finished','parked') OR attempt_id <> NEW.permit_id);
    RETURN NEW;
END;
$$;

CREATE TRIGGER retire_image_pulls AFTER UPDATE OF state ON runworker.work_run
    FOR EACH ROW WHEN (NEW.state IN ('publishing','finished','parked'))
    EXECUTE FUNCTION runworker.retire_image_pulls();
