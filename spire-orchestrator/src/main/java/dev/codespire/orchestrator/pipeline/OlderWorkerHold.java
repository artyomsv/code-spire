package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.readmodel.ReviewRoundState;
import org.jboss.logging.Logger;

/**
 * For one release (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4): a review worker from
 * before 2026-12-16 listed Majors at the round limit and did not post them, and its post is held as a Comment. Its head
 * is marked, so a factory land waits as it did for the round limit's hold; any other post clears the mark. Its own class
 * so {@link ResultSaga} does not grow for an upgrade path that the next release removes.
 */
final class OlderWorkerHold {

    private static final Logger LOG = Logger.getLogger(OlderWorkerHold.class);

    private OlderWorkerHold() {
    }

    /**
     * Marks or clears the head before the post is sent, so the land gate sees a hold first. A failed mark stops the
     * post (it is retried); a failed clear does not, since it only lets the land wait longer than needed. A hand-built
     * test saga has no state and records nothing.
     */
    static void record(ReviewRoundState state, String reviewId, String head, boolean held) {
        if (state == null) {
            return;
        }
        if (held) {
            state.markOlderWorkerHold(reviewId, head);
            return;
        }
        try {
            state.clearOlderWorkerHold(reviewId);
        } catch (RuntimeException unwritable) { // the next post clears it again
            LOG.errorf(unwritable, "Could not clear an older worker's hold on %s", reviewId);
        }
    }
}
