package dev.codespire.contract.event;

import dev.codespire.contract.work.HarnessPayer;
import java.util.Objects;

/** A spent review permit after INTERNAL refusal and an unchanged destination. Readiness paid for the build.
 * A subsequent loss of the checkpoint for this attempt can only withdraw availability. */
public record RunPublicationParked(String runId, dev.codespire.contract.work.WorkRunBinding work,
                            java.util.UUID deliveryAttemptId, String head, String reviewedHead,
                            boolean available) implements RunResult {
    public RunPublicationParked {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(work);
        Objects.requireNonNull(deliveryAttemptId);
        if (!head.matches("[0-9a-f]{40}") || !reviewedHead.matches("[0-9a-f]{40}"))
            throw new IllegalArgumentException("Publication requires full commit ids");
    }

    @Override public RunPublicationParked withPayer(HarnessPayer member) { return this; }
}
