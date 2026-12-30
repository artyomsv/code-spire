-- A work item stores the PR in its execution history. Narrow notices to active reviews
-- in its repository without decoding history in the trigger.
CREATE FUNCTION notify_work_review_changed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    item text;
    previous_repo uuid;
    current_repo uuid;
BEGIN
    IF TG_TABLE_NAME = 'review_post_pending' THEN
        SELECT repository_id INTO previous_repo FROM review_status WHERE review_id = OLD.review_id;
        SELECT repository_id INTO current_repo FROM review_status WHERE review_id = NEW.review_id;
    ELSE
        previous_repo := OLD.repository_id;
        current_repo := NEW.repository_id;
    END IF;
    FOR item IN
        SELECT w.id FROM work_item w
         WHERE w.phase = 'review' AND w.workflow_status = 'active'
           AND w.repository_id IN (previous_repo, current_repo)
    LOOP
        PERFORM pg_notify('work_item_changed', item);
    END LOOP;
    RETURN NULL;
END;
$$;

CREATE TRIGGER work_item_changed_review_status
    AFTER INSERT OR DELETE OR UPDATE OF repository_id, pr_id, status, commit_sha, run_token, post_state, post_wait_reason,
        post_resume_at, retry_at, archived_at, pr_state, last_posted_commit, degraded ON review_status
    FOR EACH ROW EXECUTE FUNCTION notify_work_review_changed();
CREATE TRIGGER work_item_changed_review_checks_wait
    AFTER INSERT OR DELETE OR UPDATE OF state, head_commit, conflicting ON review_checks_wait
    FOR EACH ROW EXECUTE FUNCTION notify_work_review_changed();
CREATE TRIGGER work_item_changed_review_post_pending
    AFTER INSERT OR DELETE OR UPDATE ON review_post_pending
    FOR EACH ROW EXECUTE FUNCTION notify_work_review_changed();
