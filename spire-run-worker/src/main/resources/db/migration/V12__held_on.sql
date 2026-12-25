-- A held build names the host that made it, and not only the arm (artyomsv/code-spire#680). With the arm alone, a worker on
-- another host of the same arm finds no unit here, and records a build that is still there as removed.
--
-- held_on: the arm in lower case, a colon, and the name of the host. Also set for a build that a build store has: its
--   containers and volumes stay on that host until handoff_dropped_at. Null: an older worker claimed the build. A worker
--   names such rows when it starts and in each retention sweep (HeldHosts), and until then the arm decides, as before.
ALTER TABLE runworker.work_run ADD COLUMN held_on TEXT;
