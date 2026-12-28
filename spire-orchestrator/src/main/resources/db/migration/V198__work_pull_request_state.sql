-- What the periodic read of an item's pull request saw last (WorkPullRequestWatch, every 2 minutes), for the Deliver step
-- of the work item page. Display only: land and every other decision read the forge themselves. No title and no text.
--
-- read_at is when the read began, by this database's clock, so an older read never replaces a newer one. It is no fact of
-- the pull request: a read that found nothing new moves it and sends no notice, or each open page would read again every
-- 2 minutes. NULL means that the read did not say.
CREATE TABLE work_pull_request_state (
    work_item_id        TEXT        NOT NULL REFERENCES work_item(id) ON DELETE CASCADE,
    pr_number           BIGINT      NOT NULL,
    state               TEXT        NOT NULL CHECK (state IN ('open', 'closed')),
    merged              BOOLEAN     NOT NULL,
    draft               BOOLEAN,
    head_sha            TEXT        NOT NULL,
    head_branch         TEXT        NOT NULL,
    base_branch         TEXT        NOT NULL,
    conflict            BOOLEAN,
    checks_state        TEXT,
    checks_done         INT         NOT NULL,
    checks_total        INT         NOT NULL,
    -- At most PullRequestLander.MAX_FAILED_CHECKS: the read names no more.
    checks_failed       INT         NOT NULL,
    -- Ended without a verdict, a skipped check for example.
    checks_inconclusive INT         NOT NULL,
    -- All of the size, or none of it.
    additions           INT,
    deletions           INT,
    changed_files       INT,
    commits             INT,
    opened_at           TIMESTAMPTZ,
    read_at             TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (work_item_id, pr_number)
);

CREATE TRIGGER work_item_changed_work_pull_request_state AFTER INSERT OR DELETE ON work_pull_request_state
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
CREATE TRIGGER work_item_changed_work_pull_request_state_update AFTER UPDATE ON work_pull_request_state FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{read_at}'::text[] IS DISTINCT FROM to_jsonb(NEW) - '{read_at}'::text[])
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
