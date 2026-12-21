-- One review fix batch (artyomsv/code-spire#623): Review mode 'auto' answers a review that holds a factory pull request
-- with one fix run for every open finding of that review, the blocking ones first, on the same branch, then waits for
-- the review of the pushed head.
--
-- fix_id is the review attempt the batch answers (the REVIEW_FIX_REQUESTED fact's attempt id). At most one batch is
-- ever made per item, generation and reviewed head: a recheck, a redelivered event or a restart that observes the same
-- blocked head finds this row and waits for a person instead of fixing the same head twice.
--
-- 'fixing' while the batch's build, verify, push and the review of the pushed head run; 'done' once a later head's
-- review was observed (still_open counts the targets that review still holds open); 'handed' when the item went to the
-- operator (reason names why, note what: the limit, or the stop's reason), and 'ended' when the item left the loop
-- another way: a close, a merge, a land fix, a readmission or a Stop (reason is that fact's reason).
CREATE TABLE work_review_fix (
    fix_id        UUID        PRIMARY KEY,
    work_item_id  TEXT        NOT NULL,
    generation    BIGINT      NOT NULL,
    pr_number     BIGINT      NOT NULL,
    review_id     TEXT        NOT NULL,
    reviewed_head TEXT        NOT NULL,
    state         TEXT        NOT NULL CHECK (state IN ('fixing', 'done', 'handed', 'ended')),
    reason        TEXT,
    note          TEXT,
    target_count  INT         NOT NULL,
    -- Tink, AAD work-review-fix:<fix_id>: the targets (location, severity, message), which may quote source.
    targets       BYTEA       NOT NULL,
    -- Tink, AAD work-review-fix-left:<fix_id>: the targets the fixer left and its reasons; agent-written text.
    left_targets  BYTEA,
    -- Whether the item's build model is the repository's review model (AUTONOMY.md: the two must differ). A warning only.
    same_model    BOOLEAN     NOT NULL DEFAULT false,
    fixed_head    TEXT,
    still_open    INT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (work_item_id, generation, reviewed_head)
);

CREATE INDEX work_review_fix_item ON work_review_fix (work_item_id, generation, created_at);
CREATE INDEX work_review_fix_review ON work_review_fix (review_id) WHERE state = 'fixing';

CREATE TRIGGER work_item_changed_work_review_fix AFTER INSERT OR DELETE ON work_review_fix
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');
CREATE TRIGGER work_item_changed_work_review_fix_update AFTER UPDATE ON work_review_fix FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{updated_at}'::text[] IS DISTINCT FROM to_jsonb(NEW) - '{updated_at}'::text[])
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');
