-- CREDENTIAL_RATE_LIMITED joins V103's closed set; RunFailureCauseTest reads the newest CHECK.
ALTER TABLE factory_run DROP CONSTRAINT IF EXISTS factory_run_failure_cause_closed;

ALTER TABLE factory_run
    ADD CONSTRAINT factory_run_failure_cause_closed
    CHECK (failure_cause IS NULL OR failure_cause IN (
        'BAD_COMMAND', 'IMAGE_UNAVAILABLE', 'PUBLISHER_MISCONFIGURED', 'RUNTIME_UNAVAILABLE',
        'CREDENTIAL_REJECTED', 'ALL_CREDENTIALS_EXHAUSTED', 'AGENT_FAILED', 'MODEL_UNAVAILABLE',
        'AGENT_TIMEOUT', 'BLOCKED_EGRESS', 'SANDBOX_LOST', 'CLONE_FAILED', 'GATE_REFUSED',
        'PUSH_REJECTED', 'PUSH_TRANSPORT_FAILED', 'NON_FAST_FORWARD', 'BUNDLE_UNREADABLE',
        'DROPPED_COMMIT', 'SALVAGE_FAILED', 'DISPATCH_FAILED', 'DISPATCH_UNCERTAIN', 'CANCELLED',
        'WORKER_FAILED', 'RESULT_UNPUBLISHABLE', 'ARTIFACT_MISSING', 'CHECKPOINT_MISSING',
        'START_NOT_DESCENDED', 'UNCLASSIFIED',
        'CREDENTIAL_RATE_LIMITED'));

-- A pool member's last reported vendor usage: numbers only, no source, no secret (design 4.4).
ALTER TABLE harness_credential ADD COLUMN usage_observed_at TIMESTAMPTZ, ADD COLUMN usage_numbers JSONB;

-- A rate-limited run's claim on its seat rest, written in the rest's own transaction (SeatRestClaims): a replayed
-- failure finds it and rests nothing; a failed rest write rolls it back, so a redelivery rests once.
ALTER TABLE factory_run ADD COLUMN credential_feedback_at TIMESTAMPTZ;
