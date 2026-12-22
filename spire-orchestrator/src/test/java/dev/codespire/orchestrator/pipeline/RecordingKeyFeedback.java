package dev.codespire.orchestrator.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A {@link ReviewKeyFeedback} test fake: keeps which round, or which key of a failed agent call, would be checked.
 * Overridden because every such failure reaches it, and the real one reads a database and asks the vendor, on another
 * thread. Which key an agent's call names runs for real, over the test's own {@code keyUse}.
 */
class RecordingKeyFeedback extends ReviewKeyFeedback {

    /** One {@code reviewId|slot} for each check asked for. */
    final List<String> asked = new ArrayList<>();
    /** Each key a failed call named, or was sent with, that the vendor would be asked about. */
    final List<UUID> checked = new ArrayList<>();

    RecordingKeyFeedback() {
        checks = Runnable::run;
    }

    @Override
    void check(UUID keyId) {
        checked.add(keyId);
    }

    @Override
    public void generateFailed(String reviewId, String slot) {
        asked.add(reviewId + "|" + slot);
    }
}
