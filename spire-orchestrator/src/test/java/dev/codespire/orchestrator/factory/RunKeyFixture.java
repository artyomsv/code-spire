package dev.codespire.orchestrator.factory;

import jakarta.inject.Inject;

import java.util.UUID;

/** A run that was given a key of the pool, and the feedback that its outcome is sent to. */
abstract class RunKeyFixture extends HarnessPoolFixture {

    @Inject
    FactoryRunProjection projection;

    @Inject
    RunCredentialFeedback feedback;

    String runOn(UUID credential) {
        String runId = "run::github:TEST-acme/app:cred-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-RUN-MODEL", "main",
                "abc1234", "spire/x", "spire-bot", credential), null, null);
        return runId;
    }
}
