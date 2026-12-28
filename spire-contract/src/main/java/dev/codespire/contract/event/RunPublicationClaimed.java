package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;
import java.util.Objects;
import java.util.UUID;

/** The worker committed this claim. It says nothing about the outcome of the write. */
public record RunPublicationClaimed(String runId, UUID deliveryAttemptId, java.time.Instant permitIssuedAt) implements RunResult {
    public RunPublicationClaimed {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(deliveryAttemptId);
    }

    @Override public RunPublicationClaimed withPayer(HarnessPayer member) { return this; }
}
