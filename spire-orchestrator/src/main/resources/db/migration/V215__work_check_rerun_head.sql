-- V200 allowed multiple tries. Their PR is in encrypted item history, so leave them intact.
ALTER TABLE work_check_rerun
    ADD COLUMN repository_id UUID,
    ADD COLUMN pr_number BIGINT,
    ADD CONSTRAINT work_check_rerun_identity CHECK ((repository_id IS NULL) = (pr_number IS NULL));

CREATE UNIQUE INDEX work_check_rerun_head
    ON work_check_rerun (work_item_id, repository_id, pr_number, head_commit)
    WHERE repository_id IS NOT NULL;
