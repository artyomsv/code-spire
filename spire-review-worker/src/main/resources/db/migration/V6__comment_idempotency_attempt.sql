-- Review agents 2b (review of PR #502): the attempt of a separate agent's call that owns its claim. A failed attempt
-- keeps its failure on the claim, and only the next attempt may take it over; an older attempt's copy never takes it
-- back, and its cleanup never deletes a newer attempt's claim. NULL (every other claim, and agent claims written
-- before this column) reads as attempt 1. Nullable, no default: safe on a live database.
ALTER TABLE comment_idempotency ADD COLUMN attempt INT;
