-- One user of a held build at a time (artyomsv/code-spire#667).
--
-- cleaned_at: when nothing of the verify attempt was left in the runtime. A row without it owes a removal, so the next
--   user of the held build removes what is left, also after a restart and also when the attempt itself has finished.
--   Rows that finished before this migration are taken as cleaned: each worker removed its own attempt.
ALTER TABLE runworker.work_verify ADD COLUMN cleaned_at TIMESTAMPTZ;

UPDATE runworker.work_verify SET cleaned_at = updated_at WHERE state = 'finished';

CREATE INDEX work_verify_owed ON runworker.work_verify(run_id) WHERE cleaned_at IS NULL;

-- A build that is ready still counts as the user of the build it started from, until that one is retired.
DROP INDEX runworker.work_run_started_from;
CREATE INDEX work_run_started_from ON runworker.work_run(start_from_run_id) WHERE state IN ('building','ready');
