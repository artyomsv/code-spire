-- Review agents 2b (review of PR #502, H-1): when the sweep sent a silent agent entry a replay-only command, which asks
-- the worker for an answer already stored under the entry's claim and can start no paid call. It is sent once a lease
-- after the fan-out's deadline, when no call can still store an answer, and the entry fails for silence only a lease
-- after it. NULL: no replay sent for the current attempt. Nullable, no default: safe on a live database.
ALTER TABLE review_agent_call ADD COLUMN replayed_at TIMESTAMPTZ;
