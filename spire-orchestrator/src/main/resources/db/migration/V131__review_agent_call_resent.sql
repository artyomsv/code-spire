-- Review agents 2b (review of PR #502, H-1): when the sweep sent a dispatched but silent agent entry its command once more
-- near the fan-out's deadline. A worker that stored its answer and died before announcing it then replays the stored
-- answer (no new call), so the paid findings and their charge are not lost. NULL: not re-sent. Nullable, no default:
-- safe on a live database.
ALTER TABLE review_agent_call ADD COLUMN resent_at TIMESTAMPTZ;
