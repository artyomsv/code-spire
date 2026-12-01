package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.review.run.RecordingSupersedeListener;
import dev.codespire.orchestrator.review.run.ReviewRunSupersedeListener;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Seen live on 2026-12-01 (code-spire#464, "After checks finish", a harness review): round 1 started once its checks
 * finished, a push admitted round 2 to wait for its own, and round 1's run ran to its end and was paid for, its answer
 * dropped. The new head's {@code ReviewSuperseded}, as the real lifecycle publishes it on {@code cs.events}, must reach
 * the supersede listener at a position that names round 1, whether the new round starts at once or waits.
 */
class WaitingHeadSupersedeTest extends ChecksWaitFixture {

    private final List<String> cancelled = new ArrayList<>();

    private final InMemoryReviewLifecycle lifecycle = new InMemoryReviewLifecycle(requested -> state = requested);

    @Override
    ReviewStartGate gate() {
        ReviewStartGate gate = super.gate();
        gate.lifecycle = lifecycle.service();
        return gate;
    }

    @Test
    void aNewHeadThatWaitsForItsChecksCancelsTheStartedRoundsRun() {
        requestRun(HEAD);
        verdict = green();
        resolver().wake(REPOSITORY_ID, new ChecksChanged(REPO, HEAD));
        assertEquals(1, fetches().size(), "round 1 started once its checks finished");

        verdict = ChecksVerdict.PENDING;
        requestRun(NEXT_HEAD);
        assertEquals(1, fetches().size(), "round 2 sends nothing while it waits");
        assertTrue(waits.isWaiting(REVIEW_ID), "round 2 waits for its checks");

        ReviewRunSupersedeListener listener = RecordingSupersedeListener.of(lifecycle::roundSupersededAt, cancelled);
        for (EventEnvelope envelope : lifecycle.published()) listener.on(envelope);
        assertEquals(List.of(REVIEW_ID + "@1"), cancelled, "round 1's run is cancelled, round 2 is left alone");
    }
}
