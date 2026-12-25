-- What is known about a failed run beside its cause: the code and message the harness reported, its session, the vendor's
-- request id, and whether a commit was pushed (artyomsv/code-spire#626). JSON text written once and read whole, like
-- blocked_changes. The run worker removed the credentials and bounded every part. Null for a run that did not fail and for
-- every run from before this column: its failure_detail still says the same in one line.
ALTER TABLE factory_run ADD COLUMN failure_facts TEXT;
