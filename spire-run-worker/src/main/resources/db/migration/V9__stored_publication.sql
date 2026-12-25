-- A held build that a build store has can be published with nothing of it left on this arm (artyomsv/code-spire#675). An arm
-- whose unit goes with its work has no other place to remember what its publisher did.
--
-- permit_issued_at: with permit_id it names the one permit of a publication. One delivery attempt gets several permits.
-- publish_from: where the publisher of this permit reads the build. Written once, before the publisher is made, so a
--   recovery never takes the other place: a publisher that read the first one may have pushed already.
-- publisher_started_at: written after a publisher was made, and right before it is started. From here it may have pushed,
--   whether its container can still be found or not.
-- A row that an older worker claimed has a permit_id and no permit_issued_at: nobody knows whether its publisher started.
ALTER TABLE runworker.work_run
    ADD COLUMN permit_issued_at TIMESTAMPTZ,
    ADD COLUMN publish_from TEXT,
    ADD COLUMN publisher_started_at TIMESTAMPTZ,
    ADD CONSTRAINT work_run_publish_from CHECK (publish_from IN ('DISK', 'STORE')),
    ADD CONSTRAINT work_run_publisher_started CHECK (publisher_started_at IS NULL OR publish_from IS NOT NULL);

COMMENT ON COLUMN runworker.work_run.held_by IS
    'The arm that made the unit. It also publishes a build that only a build store has, and removes what is left of it.';
