-- The order of what the run workers say about where a finished build can be read (artyomsv/code-spire#680). Two such answers can
-- travel under two keys of the topic, so an older one can arrive last. A worker takes the next number before it reads the row
-- of the build, and the orchestrator keeps the place with the highest one. A sequence and not a time: the clock of the database
-- can be set back.
CREATE SEQUENCE runworker.held_place_order;
