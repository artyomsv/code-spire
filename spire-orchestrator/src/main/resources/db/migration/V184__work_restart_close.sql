-- Only the transaction inserting the intent may authorize a send. Recovery is read-only at the forge.
CREATE TABLE work_restart_close (
    work_item_id TEXT NOT NULL REFERENCES work_item(id) ON DELETE CASCADE,
    generation BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    repository_id UUID NOT NULL,
    review_id TEXT NOT NULL,
    pr_number BIGINT NOT NULL,
    target_digest TEXT NOT NULL,
    source_branch TEXT NOT NULL,
    target_branch TEXT NOT NULL,
    head TEXT NOT NULL,
    choice TEXT NOT NULL CHECK (choice IN ('BACK_TO_PLAN','START_OVER')),
    binding TEXT NOT NULL,
    requested_by TEXT NOT NULL,
    note BYTEA NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('sending','uncertain','closed','applied')),
    claimed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (work_item_id, generation),
    UNIQUE (repository_id, pr_number)
);
CREATE UNIQUE INDEX work_restart_close_pending ON work_restart_close(review_id) WHERE state <> 'applied';
CREATE TRIGGER work_item_changed_work_restart_close AFTER INSERT OR UPDATE OR DELETE ON work_restart_close
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
