-- Review agents 2b (review of PR #502, mole): a fan-out is closed, not deleted, once its merged review was handed on,
-- failed, or its run is no longer current. The kept row is the receipt that makes a redelivered AgentsPlanned of this
-- review, commit and run open nothing again; a closed row is never swept, dispatched or merged. Rows still go with
-- their review (ON DELETE CASCADE). NULL: open. Nullable, no default: safe on a live database.
ALTER TABLE review_agent_fanout ADD COLUMN closed_at TIMESTAMPTZ;
