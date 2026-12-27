package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.readmodel.PullRequestEnd;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A close that no webhook reported ends the review that was seen, and nothing newer (artyomsv/code-spire#777). */
class PullRequestCloseTest {

    private static final String REVIEW = "github:TEST-owner/TEST-repo#7";
    private static final String HEAD = "a".repeat(40);
    private static final String NEXT_HEAD = "b".repeat(40);
    private static final String HOW = "TEST-how";

    private final InMemoryLifecycle lifecycle = new InMemoryLifecycle(REVIEW, HEAD);
    private final FakeCloseReads reads = new FakeCloseReads();
    /** Every write in order: states, "answering" marks, history lines and stopped runs. */
    private final List<String> written = new ArrayList<>();
    /** What the one write of a found close answers. */
    private PullRequestEnd.Outcome outcome = PullRequestEnd.Outcome.ENDED;
    private final List<PullRequestEnd> ends = new ArrayList<>();
    private PullRequestClose closes;

    @BeforeEach
    void wire() {
        closes = TestPullRequestClose.of(lifecycle, projection(), runs(), reads);
    }

    private ReviewProjection projection() {
        return new TestRepositoryProjection() {
            @Override
            public void setPrState(String reviewId, String state) {
                written.add(state);
            }

            @Override
            public PullRequestEnd.Outcome endPullRequest(PullRequestEnd end) {
                ends.add(end);
                written.add("end");
                return outcome;
            }

            @Override
            public void setAnswering(String reviewId, boolean answering) {
                written.add("answering " + answering);
            }

            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                written.add(type + ": " + detail);
            }
        };
    }

    private ReviewRunCancellation runs() {
        return new ReviewRunCancellation() {
            @Override
            public void close(String reviewId) {
                written.add("runs stopped");
            }

            @Override
            public void supersede(String reviewId, int supersededRound) {
                throw new AssertionError("a close never supersedes a round");
            }
        };
    }

    private void push(String head) {
        lifecycle.handle(REVIEW, new RecordCommand.RequestReview(head, "TEST-push", false));
        lifecycle.recorded().clear();
    }

    @Test
    void aMergedPullRequestEndsItsReview() {
        assertTrue(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertEquals(ReviewState.Status.CANCELLED, lifecycle.currentState(REVIEW).status());
        assertEquals(List.of(new PullRequestEnd(REVIEW, "MERGED", 1, "merged, TEST-how")), ends);
        assertEquals(List.of("end", "runs stopped"), written, "the runs are stopped after the state is stored");
    }

    @Test
    void aPullRequestClosedWithoutAMergeIsClosed() {
        assertTrue(closes.found(closes.seen(REVIEW), CloseReason.DECLINED, HOW));
        assertEquals(List.of(new PullRequestEnd(REVIEW, "CLOSED", 1, "closed (declined), TEST-how")), ends);
    }

    /** The state before the runs: a run admitted between the two is refused by the state, or it is live and stopped. */
    @Test
    void theWebhooksCloseWritesTheStateBeforeItStopsTheRuns() {
        closes.reported(REVIEW, CloseReason.MERGED);
        assertEquals(List.of(new RecordCommand.CancelReview("MERGED")), lifecycle.recorded());
        assertEquals(List.of("MERGED", "answering false", "PullRequestClosed: merged", "runs stopped"), written);
    }

    /** A completed review has no run to end; its badge, its history and its reply runs still follow the close. */
    @Test
    void aReviewWithNoRunIsClosedWithNoCommand() {
        lifecycle.handle(REVIEW, new RecordCommand.CancelReview("TEST-ended"));
        lifecycle.recorded().clear();
        assertTrue(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertTrue(lifecycle.recorded().isEmpty(), lifecycle.recorded().toString());
        assertEquals(List.of("end", "runs stopped"), written);
    }

    @Test
    void aRoundThatStartedSinceKeepsItsRun() {
        PullRequestClose.Seen seen = closes.seen(REVIEW);
        push(NEXT_HEAD);
        assertFalse(closes.found(seen, CloseReason.MERGED, HOW));
        assertTrue(lifecycle.currentState(REVIEW).isReviewing());
        assertTrue(written.isEmpty(), written.toString());
    }

    /** A push accepted between the state read and the command: the aggregate refuses the command, so nothing is closed. */
    @Test
    void aRoundAcceptedInsideTheCloseKeepsItsRun() {
        InMemoryLifecycle racing = new InMemoryLifecycle(REVIEW, HEAD);
        ReviewState before = racing.currentState(REVIEW);
        racing.handle(REVIEW, new RecordCommand.RequestReview(NEXT_HEAD, "TEST-push", false));
        closes.lifecycle = new dev.codespire.orchestrator.lifecycle.ReviewLifecycleService() {
            @Override
            public ReviewState currentState(String reviewId) {
                return before;
            }

            @Override
            public List<dev.codespire.contract.event.DomainEvent> handle(String reviewId, RecordCommand command) {
                return racing.handle(reviewId, command);
            }
        };
        assertFalse(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertTrue(racing.currentState(REVIEW).isReviewing());
        assertTrue(written.isEmpty(), written.toString());
    }

    /** The report may be a reopening, which the forge's older answer does not know. */
    @Test
    void aReportSinceTheReadClosesNothing() {
        PullRequestClose.Seen seen = closes.seen(REVIEW);
        reads.lastReport++;
        assertFalse(closes.found(seen, CloseReason.MERGED, HOW));
        assertTrue(lifecycle.recorded().isEmpty());
        assertTrue(written.isEmpty(), written.toString());
    }

    /** The write itself saw a newer report, so it wrote nothing and no run is stopped. */
    @Test
    void aReportDuringTheCloseStopsNoRun() {
        outcome = PullRequestEnd.Outcome.MOVED_ON;
        assertFalse(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertEquals(List.of("end"), written);
    }

    @Test
    void anArchivedReviewStaysFrozen() {
        reads.archived = true;
        assertFalse(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertTrue(lifecycle.recorded().isEmpty());
        assertTrue(written.isEmpty(), written.toString());
    }

    @Test
    void aReviewWithNoRowIsLeftAlone() {
        reads.registered = false;
        assertFalse(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertTrue(lifecycle.recorded().isEmpty());
        assertTrue(written.isEmpty(), written.toString());
    }

    /** A second orchestrator, or the webhook that came after all: the review is ended, so the caller is done with it. */
    @Test
    void aReviewThatEndedBeforeIsEnded() {
        outcome = PullRequestEnd.Outcome.ENDED_BEFORE;
        assertTrue(closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW));
        assertEquals(List.of("end", "runs stopped"), written);
    }

    @Test
    void theCloseHoldsTheReviewsRoundLock() {
        List<String> locked = new ArrayList<>();
        closes.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                locked.add(reviewId);
                assertTrue(written.isEmpty(), "nothing is written before the lock is held");
                return work.get();
            }
        };
        closes.found(closes.seen(REVIEW), CloseReason.MERGED, HOW);
        assertEquals(List.of(REVIEW), locked);
    }

    @Test
    void onlyAMergeOrACloseIsAnEnd() {
        assertEquals(Optional.of(CloseReason.MERGED), PullRequestClose.reasonOf(PullRequestPhase.MERGED));
        assertEquals(Optional.of(CloseReason.DECLINED), PullRequestClose.reasonOf(PullRequestPhase.CLOSED));
        assertEquals(Optional.empty(), PullRequestClose.reasonOf(PullRequestPhase.OPEN));
        assertEquals(Optional.empty(), PullRequestClose.reasonOf(PullRequestPhase.UNKNOWN));
    }
}
