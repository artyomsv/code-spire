-- Which host a run worker is on, and which build another one continues (artyomsv/code-spire#680). A finished build that is on
-- a disk can be used on its own host only. It only adds, so an older orchestrator works on it.

-- The host as the worker names it: '<arm>:<name>'. Null: an older worker does not say, and counts as one that reads every build.
ALTER TABLE run_worker ADD COLUMN host TEXT;

-- The build that this one starts from, for the queue: it must know the host before it chooses a worker. Null with start_known:
-- it starts from the base or from a branch. The claim makes the same choice again and decides.
ALTER TABLE work_run_effect ADD COLUMN start_run_id TEXT;
ALTER TABLE work_run_effect ADD COLUMN start_known BOOLEAN NOT NULL DEFAULT false;
