-- A lost close webhook (artyomsv/code-spire#777).
-- When the newest read that found this round's pull request merged or closed began, by the clock of the database.
-- While it is set, nothing starts this round. NULL: no read found that, or a later read found the pull request open.
ALTER TABLE review_checks_wait ADD COLUMN ended_read_at TIMESTAMPTZ;
