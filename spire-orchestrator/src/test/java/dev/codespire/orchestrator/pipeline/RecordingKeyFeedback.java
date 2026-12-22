package dev.codespire.orchestrator.pipeline;

import java.util.ArrayList;
import java.util.List;

/**
 * A {@link ReviewKeyFeedback} test fake: keeps which round's key would be checked. Overridden because every
 * {@code generate} failure reaches it, and the real one reads the key from a database on another thread.
 */
class RecordingKeyFeedback extends ReviewKeyFeedback {

    /** One {@code reviewId|slot} for each check asked for. */
    final List<String> asked = new ArrayList<>();

    @Override
    public void generateFailed(String reviewId, String slot) {
        asked.add(reviewId + "|" + slot);
    }
}
