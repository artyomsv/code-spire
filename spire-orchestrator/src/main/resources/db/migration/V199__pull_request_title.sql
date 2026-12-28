-- The heading of the pull request on the Deliver step of the work item page. Display only, as the rest of the row.
--
-- title is a person's text: Tink-encrypted under "work-item:<id>:pull-request:<number>:title". An unchanged title keeps its
-- bytes, or each read would be a change of the row. is_final means that the pull request ended and the whole answer is kept,
-- so the page needs no other read (WorkFinishedPullRequests). A row from before this version is not final, so the pull
-- request of each completed item is read once more. NULL means that the read did not say.
ALTER TABLE work_pull_request_state
    ADD COLUMN title     BYTEA,
    ADD COLUMN merged_at TIMESTAMPTZ,
    ADD COLUMN is_final  BOOLEAN NOT NULL DEFAULT false;
