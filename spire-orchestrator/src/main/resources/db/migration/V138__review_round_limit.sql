-- Round-aware re-review, slice 4: the round limit and Re-run as full review.
--
-- round_base: the review's ReviewCompleted count when the round count last started again (Re-run as full review, a
-- retarget). The round of a review being made is max(1, completed - round_base + 1). A column, not a stream read: the
-- event payload that names the trigger is encrypted.
-- round_target_branch: the target branch the round count belongs to. Written by the first admitted run and by a reset,
-- never by a header refresh, so a retarget is still seen after a webhook that changed dest_branch without a push.
-- round_limit_head: the head the last round_limit Comment was posted on (the land gate waits on it).
-- round_limit_raised_at: when the round limit first held the pull request since the last reset; NULL when it has not.
ALTER TABLE review_status ADD COLUMN round_base INT NOT NULL DEFAULT 0;
ALTER TABLE review_status ADD COLUMN round_target_branch TEXT;
ALTER TABLE review_status ADD COLUMN round_limit_head TEXT;
ALTER TABLE review_status ADD COLUMN round_limit_raised_at TIMESTAMPTZ;
