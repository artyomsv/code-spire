-- Review agents, increment 2: separate runs on the API (docs/superpowers/specs/2026-12-05-review-agents-design.md).
--
-- review_depth: how the review's agents run. ECONOMY (every agent in one call, today's review) is what every
-- repository that exists today reviews under; STANDARD runs each repository agent alone; THOROUGH every agent. An agent
-- file's run: overrides it for that agent.
-- agent_failure: what a review does when one of its separate agents does not finish. POST_WHAT_FINISHED posts the
-- agents that finished, names the others and never approves; FAIL_REVIEW posts nothing and fails the review.
--
-- The work-item change triggers (V104) compare the whole repository row, so these columns need no trigger of their own.
ALTER TABLE repository ADD COLUMN review_depth TEXT NOT NULL DEFAULT 'ECONOMY'
    CONSTRAINT repository_review_depth_known CHECK (review_depth IN ('ECONOMY', 'STANDARD', 'THOROUGH'));
ALTER TABLE repository ADD COLUMN agent_failure TEXT NOT NULL DEFAULT 'POST_WHAT_FINISHED'
    CONSTRAINT repository_agent_failure_known CHECK (agent_failure IN ('POST_WHAT_FINISHED', 'FAIL_REVIEW'));
