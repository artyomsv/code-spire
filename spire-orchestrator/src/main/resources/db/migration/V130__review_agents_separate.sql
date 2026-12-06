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

-- A review's separate agent calls on the API path, from AgentsPlanned until FindingsMerged is posted (review agents,
-- increment 2). One fan-out row per review, commit and run; one call row per entry, agent '' being the combined group.
-- The fan-out row holds what every agent command of the review repeats, so a retry sent later builds the same plan:
-- the context, the depth and the repository agent cap the lead planned with. verdicts is the reconcile's JSON,
-- Tink-encrypted with AAD = review_id: on a re-review it quotes prior findings. agent_failure is the repository's policy
-- when the row opened, pinned so a setting changed mid-review does not change this review. deadline_at is every
-- agent's deadline and each command's notAfter. merge_sent_at is when the MergeFindings was last sent; the sweep sends
-- it again once its lease passed, until the merged review is posted and the row closed.
-- The row goes with its review (ON DELETE CASCADE), as review_checks_wait (V121) does.
CREATE TABLE review_agent_fanout (
    review_id       VARCHAR(512) NOT NULL REFERENCES review_status (review_id) ON DELETE CASCADE,
    commit_sha      TEXT        NOT NULL,
    run             INTEGER     NOT NULL,
    pr_id           BIGINT      NOT NULL,
    context_ref     TEXT,
    depth           TEXT        NOT NULL CHECK (depth IN ('ECONOMY', 'STANDARD', 'THOROUGH')),
    max_repo_agents INTEGER     NOT NULL,
    verdicts        TEXT        NOT NULL,
    agent_failure   TEXT        NOT NULL CHECK (agent_failure IN ('POST_WHAT_FINISHED', 'FAIL_REVIEW')),
    deadline_at     TIMESTAMPTZ NOT NULL,
    merge_sent_at   TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (review_id, commit_sha, run)
);

CREATE INDEX review_agent_fanout_deadline ON review_agent_fanout (deadline_at);

-- One row per entry of a fan-out. OUTSTANDING until it ANSWERED or FAILED. attempt counts the dispatches: a retryable
-- failure is sent once more (attempt 2) at retry_at. dispatched_at is set after the command was sent, so an entry is
-- sent once; only a crash between the send and the mark sends it again.
CREATE TABLE review_agent_call (
    review_id     VARCHAR(512) NOT NULL,
    commit_sha    TEXT        NOT NULL,
    run           INTEGER     NOT NULL,
    agent         TEXT        NOT NULL,
    state         TEXT        NOT NULL CHECK (state IN ('OUTSTANDING', 'ANSWERED', 'FAILED')),
    attempt       INTEGER     NOT NULL DEFAULT 1,
    dispatched_at TIMESTAMPTZ,
    retry_at      TIMESTAMPTZ,
    failure       TEXT,
    PRIMARY KEY (review_id, commit_sha, run, agent),
    FOREIGN KEY (review_id, commit_sha, run) REFERENCES review_agent_fanout ON DELETE CASCADE,
    CHECK ((state = 'FAILED') = (failure IS NOT NULL))
);

CREATE INDEX review_agent_call_retry ON review_agent_call (retry_at) WHERE state = 'OUTSTANDING' AND retry_at IS NOT NULL;
