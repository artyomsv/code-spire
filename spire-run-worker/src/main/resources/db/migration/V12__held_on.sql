-- A held build names the host that made it, and not only the arm (artyomsv/code-spire#680). With the arm alone, a worker on
-- another host of the same arm finds no unit here, and records a build that is still there as removed.
--
-- held_on: the arm in lower case, a colon, and the name of the host. Also set for a build that a build store has: its
--   containers and volumes stay on that host until handoff_dropped_at. Null: an older worker claimed the build. A worker
--   names such rows when it starts and in each retention sweep (HeldHosts): each one that its runtime lists, and all of its
--   arm while no other host is known. Nobody removes the disk of a build without a name, or records that it is gone. A removal
--   that finds the build on its host names it first. A build whose disk was dropped on Docker needs no name: any host closes it.
-- run_host: each host whose worker has started, with a build or without one. So the first host that builds does not take the
--   unnamed builds of another one that has only told its name.
ALTER TABLE runworker.work_run ADD COLUMN held_on TEXT;

CREATE TABLE runworker.run_host (
    host TEXT PRIMARY KEY,
    arm TEXT NOT NULL
);
