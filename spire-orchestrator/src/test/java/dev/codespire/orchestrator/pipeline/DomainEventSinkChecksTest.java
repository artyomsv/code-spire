package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.checks.SkippedStatus;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The read-model statuses review waits for CI adds (V121): a skip for failed checks projects {@code skipped}, a close
 * still projects {@code cancelled}, and a superseded head whose successor waits for its checks keeps that status.
 */
class DomainEventSinkChecksTest {

    private static final String REVIEW_ID = "github:TEST-owner/TEST-repo#7";

    private final List<String> statuses = new ArrayList<>();
    private boolean waiting;

    /** Fenced to the run it ended (SkippedStatus): the skip's own position in the stream goes with it. */
    @Test
    void aSkipForFailedChecksIsProjectedSkippedAtItsSequence() {
        sink().on(event(new DomainEvent.ReviewCancelled(ChecksWaitStatus.CHECKS_FAILED)));
        assertEquals(List.of(ChecksWaitStatus.SKIPPED + "@2"), statuses);
    }

    @Test
    void aCompletionCarriesItsHeadSummaryAndStreamPosition() {
        sink().on(event(new DomainEvent.ReviewCompleted("head", "review:1")));
        assertEquals(List.of("head/review:1@2"), statuses);
    }

    @Test
    void aCloseIsStillProjectedCancelled() {
        sink().on(event(new DomainEvent.ReviewCancelled("TEST-closed")));
        assertEquals(List.of("cancelled@2"), statuses);
    }

    @Test
    void aFailureCarriesItsCommitAndStreamPosition() {
        sink().on(event(new DomainEvent.ReviewFailedTerminally("head", "generate")));
        assertEquals(List.of("failed/head@2"), statuses);
    }

    @Test
    void aSupersededHeadWhoseSuccessorWaitsKeepsTheWaitingStatus() {
        waiting = true;
        sink().on(event(new DomainEvent.ReviewSuperseded("TEST-old-head")));
        assertEquals(List.of(), statuses);
    }

    @Test
    void aSupersededHeadWithNoWaitCarriesItsCommitAndStreamPosition() {
        sink().on(event(new DomainEvent.ReviewSuperseded("TEST-old-head")));
        assertEquals(List.of("TEST-old-head@2"), statuses);
    }

    private static EventEnvelope event(Object payload) {
        return EventEnvelope.domain(REVIEW_ID, 2, "TEST-correlation", null, payload);
    }

    /** Every method the projection path reaches is overridden: an un-overridden one would open a real database. */
    private DomainEventSink sink() {
        DomainEventSink sink = new DomainEventSink();
        sink.timeline = new TimelineBroadcaster() {
            @Override
            public void record(String lane, String type, String reviewId, String detail) {
            }
        };
        sink.projection = new ReviewProjection() {
            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
            }

            @Override
            public void projectCompletion(String reviewId, dev.codespire.contract.event.DomainEvent.ReviewCompleted event, long sequence) {
                statuses.add(event.commit() + "/" + event.summaryCommentId() + "@" + sequence);
            }

            @Override
            public void projectSuperseded(String reviewId, String commit, long sequence) {
                statuses.add(commit + "@" + sequence);
            }

            @Override
            public void projectCancellation(String reviewId, long sequence) {
                statuses.add("cancelled@" + sequence);
            }

            @Override
            public void projectTerminalFailure(String reviewId, String commit, long sequence) {
                statuses.add("failed/" + commit + "@" + sequence);
            }
        };
        sink.skippedStatus = new SkippedStatus() {
            @Override
            public void project(String reviewId, long sequence) {
                statuses.add(ChecksWaitStatus.SKIPPED + "@" + sequence);
            }
        };
        sink.checksWaits = new ChecksWaitStore() {
            @Override
            public boolean isWaiting(String reviewId) {
                return waiting;
            }
        };
        return sink;
    }
}
