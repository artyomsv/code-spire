-- A 'reply' tracker row answers a command on the ticket that the factory refused (artyomsv/code-spire#621). It is
-- bound to the generation, like 'draft', and its id is derived from the delivery, so one delivery gets one reply.
-- Unlike 'draft' it survives a takeover: the person who typed the command is still owed the reason.
ALTER TABLE work_tracker_outbox DROP CONSTRAINT IF EXISTS work_tracker_outbox_effect_class_check;
ALTER TABLE work_tracker_outbox ADD CONSTRAINT work_tracker_outbox_effect_class_check
    CHECK (effect_class IN ('phase', 'post_land', 'draft', 'reply'));

-- The comment a reply answers. It may be restricted or deleted while the reply waits, so the tracker is asked about it
-- just before the write. A 'reply' row without it is never sent. Null in every other class.
ALTER TABLE work_tracker_outbox ADD COLUMN reply_comment_id TEXT;
