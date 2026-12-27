package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.FoundClose;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.Row;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a close does, reported by a webhook or found by a read, once and repeated (artyomsv/code-spire#777). */
class PullRequestCloseTest {

    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String REVIEW = ReviewIds.reviewId(REPO, 7);
    private static final PullRequestClosed REPORTED = new PullRequestClosed(REPO, 7, CloseReason.MERGED);
    private static final PullRequestClosed FOUND =
            new PullRequestClosed(REPO, 7, CloseReason.MERGED, new FoundClose(1, "TEST-how"));

    private final FakeCloseReads reads = new FakeCloseReads();
    /** Every step in order: the lock, the cancel, the states, the "answering" marks, the stopped runs, the lines. */
    private final List<String> steps = new ArrayList<>();
    /** Whether a run is going on, which a cancel ends. */
    private boolean reviewing = true;
    private boolean runsFail;
    private PullRequestClose closes;

    @BeforeEach
    void wire() {
        reads.row = new Row("OPEN", "reviewing", 1, 0);
        closes = TestPullRequestClose.of(lifecycle(), projection(), runs());
        closes.reads = reads;
        closes.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                assertEquals(REVIEW, reviewId);
                steps.add("lock");
                return work.get();
            }
        };
    }

    private ReviewLifecycleService lifecycle() {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                if (!reviewing) return List.of();
                reviewing = false;
                String reason = ((RecordCommand.CancelReview) command).reason();
                steps.add("cancel " + reason);
                return List.of(new DomainEvent.ReviewCancelled(reason));
            }

            @Override
            public void publishCancelAgain(String reviewId, String reason) {
                steps.add("publish again " + reason);
            }
        };
    }

    private ReviewProjection projection() {
        return new TestRepositoryProjection() {
            @Override
            public void setPrState(String reviewId, String state) {
                steps.add(state);
            }

            @Override
            public void setAnswering(String reviewId, boolean answering) {
                steps.add("answering " + answering);
            }

            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                steps.add(type + ": " + detail);
            }
        };
    }

    private ReviewRunCancellation runs() {
        return new ReviewRunCancellation() {
            @Override
            public void close(String reviewId) {
                if (runsFail) throw new IllegalStateException("TEST-broker is down");
                steps.add("runs stopped");
            }

            @Override
            public void supersede(String reviewId, int supersededRound) {
                throw new AssertionError("a close never supersedes a round");
            }
        };
    }

    /**
     * The state before the runs: a run admitted between the two is refused by the state, or it is live and stopped. The
     * line last: it says that the close is complete.
     */
    @Test
    void aCloseEndsTheReviewInThisOrder() {
        closes.close(REPORTED);
        assertEquals(List.of("lock", "cancel MERGED", "MERGED", "answering false", "runs stopped",
                "PullRequestClosed: merged"), steps);
    }

    @Test
    void aFoundCloseSaysHowItWasFound() {
        closes.close(FOUND);
        assertEquals("PullRequestClosed: merged, TEST-how", steps.getLast());
        assertEquals("cancel MERGED", steps.get(1));
    }

    @Test
    void aPullRequestClosedWithoutAMergeIsClosed() {
        closes.close(new PullRequestClosed(REPO, 7, CloseReason.DECLINED));
        assertTrue(steps.contains("CLOSED"), steps.toString());
        assertEquals("PullRequestClosed: closed (declined)", steps.getLast());
    }

    /** The report may be a reopening, which the forge's older answer does not know. Nothing is cancelled either. */
    @Test
    void aFoundCloseOlderThanTheLastReportEndsNothing() {
        reads.row = new Row("OPEN", "reviewing", 5, 0);
        assertTrue(closes.isLate(FOUND));
        closes.close(FOUND);
        assertTrue(steps.isEmpty(), steps.toString());
    }

    @Test
    void aFoundCloseOfAReviewWithNoRowEndsNothing() {
        reads.row = null;
        closes.close(new PullRequestClosed(REPO, 7, CloseReason.MERGED, new FoundClose(0, "TEST-how")));
        assertTrue(steps.isEmpty(), steps.toString());
    }

    /** The control: a webhook's close was sent in order, so it is never late. */
    @Test
    void aWebhooksCloseIsNeverLate() {
        reads.row = new Row("OPEN", "reviewing", 5, 0);
        assertFalse(closes.isLate(REPORTED));
        reads.row = null;
        assertFalse(closes.isLate(REPORTED));
    }

    /** Found twice, or found and then reported: one line, one cancel. */
    @Test
    void aCloseOfAnEndedReviewDoesNothing() {
        reviewing = false;
        reads.row = new Row("MERGED", "cancelled", 1, 2);
        closes.close(REPORTED);
        closes.close(FOUND);
        assertEquals(List.of("lock", "lock"), steps);
    }

    /** Reopened, and closed again: the old line does not count. */
    @Test
    void aCloseAfterAReopeningIsDone() {
        reads.row = new Row("MERGED", "reviewing", 3, 2);
        closes.close(REPORTED);
        assertEquals("PullRequestClosed: merged", steps.getLast());
    }

    /** A run that slipped in after the close is still ended, with no second line. */
    @Test
    void aRunOfAnEndedReviewIsStillEnded() {
        reads.row = new Row("MERGED", "reviewing", 1, 2);
        closes.close(REPORTED);
        assertEquals(List.of("lock", "cancel MERGED", "MERGED", "answering false", "runs stopped"), steps);
    }

    /** The first try stopped half way: the state is stored and the line is not, so the second one finishes. */
    @Test
    void aHalfDoneCloseIsFinishedByItsRedelivery() {
        runsFail = true;
        assertThrows(IllegalStateException.class, () -> closes.close(REPORTED));
        assertFalse(steps.contains("PullRequestClosed: merged"), "no line while a step is left");
        steps.clear();
        runsFail = false;
        reads.row = new Row("MERGED", "cancelled", 1, 0);
        closes.close(REPORTED);
        assertEquals(List.of("lock", "MERGED", "answering false", "runs stopped", "PullRequestClosed: merged"), steps);
    }

    /** The cancel was stored and its publish failed: the review does not show it, so it is published again. */
    @Test
    void aCancelThatNobodyHeardIsPublishedAgain() {
        reviewing = false;
        closes.close(REPORTED);
        assertEquals(List.of("lock", "publish again MERGED", "MERGED"), steps.subList(0, 3));
    }
}
