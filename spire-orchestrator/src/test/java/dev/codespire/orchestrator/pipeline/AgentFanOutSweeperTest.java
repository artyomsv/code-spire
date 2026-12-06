package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sweep finishes a review's agents when they do not (review agents 2b, Task 6): a silent agent fails at the
 * deadline and the rest merge, a due retry is sent as attempt 2, a lapsed merge is sent again, an earlier run's row is
 * closed, and a failed send leaves the row for the next sweep.
 */
class AgentFanOutSweeperTest extends AgentResultsFixture {

    private AgentFanOutSweeper sweeper;

    @BeforeEach
    void sweeper() {
        sweeper = new AgentFanOutSweeper();
        sweeper.fanOut = fanOut;
        sweeper.results = results;
        sweeper.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
    }

    @Test
    void aSilentAgentFailsAtTheDeadlineAndTheRestMerge() {
        results.planned(planned(List.of("security", "tests"), false));
        results.answered(answer("security", 1));

        sweeper.sweep(NOW.plusSeconds(3600));
        assertTrue(merges().isEmpty(), "a call may still store an answer: not failed at the deadline");
        sweeper.sweep(NOW.plusSeconds(3600 + 900)); // replayed: nothing is stored
        sweeper.sweep(NOW.plusSeconds(3600 + 1800)); // replayed again: still nothing
        assertTrue(merges().isEmpty(), "short of the ceiling a silent entry is replayed, not failed");
        sweeper.sweep(NOW.plusSeconds(3600 + 2700));

        assertEquals(List.of(new FailedAgent("tests", AgentResults.DEADLINE_FAILURE)), merges().getFirst().failed());
        assertEquals(List.of("security"), merges().getFirst().answered());
    }

    /** The re-send point: 120 s before the 3,600 s deadline. */
    private static final long RESEND_AT = 3600 - AgentFanOut.Silence.RESEND_LEAD.toSeconds();

    /**
     * Review of PR #502, H-1, the answer stored before the re-send: the worker stored its answer and died before
     * announcing it; near the deadline the entry is sent again, and the replayed answer is charged once and merged.
     */
    @Test
    void aSilentEntryIsSentOnceMoreBeforeItsDeadline() {
        results.planned(planned(List.of("security"), false));
        long resendAt = RESEND_AT;

        sweeper.sweep(NOW.plusSeconds(resendAt - 1));
        assertEquals(1, sent.size(), "not near the deadline yet");
        sweeper.sweep(NOW.plusSeconds(resendAt));
        sweeper.sweep(NOW.plusSeconds(resendAt + 30));
        results.answered(answer("security", 1)); // the worker's replay of its stored answer

        assertEquals(List.of(1, 1), sent.stream().map(GenerateAgentReview::attempt).toList(), "sent once more, same attempt");
        assertEquals(1, chargedRefs().size(), "the replayed call is charged once");
        assertEquals(List.of("security"), merges().getFirst().answered());
    }

    /**
     * Review of PR #502, H-1: with no answer at all, the entry is not failed at the deadline (a call may still store
     * one), is replayed a lease later with no gate and again a lease after that, and fails at the ceiling: dispatch,
     * re-send, two replays, then fail.
     * The composed recoveries are AgentRecoveryTest's.
     */
    @Test
    void aSilentEntryStillFailsOnceItsExtendedTimePassed() {
        results.planned(planned(List.of("security"), false));

        for (long at = RESEND_AT; at <= 3600 + 4 * 900 && failures.isEmpty(); at += 30) {
            sweeper.sweep(NOW.plusSeconds(at));
        }

        assertEquals(1, failures.size(), "nothing ever answered: the review fails");
        assertTrue(failures.getFirst().error().contains(AgentResults.DEADLINE_FAILURE), failures.getFirst().error());
        assertEquals(List.of(false, false, true, true), sent.stream().map(GenerateAgentReview::replayOnly).toList());
    }

    @Test
    void aDueRetryIsSentWithAttemptTwo() {
        results.planned(planned(List.of("security"), false));
        results.answered(failed("security", 1, true));

        sweeper.sweep(NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS - 1));
        assertEquals(1, sent.size(), "not due yet");
        sweeper.sweep(NOW.plusSeconds(AgentResults.RETRY_DELAY_SECONDS));

        assertEquals(List.of(1, 2), sent.stream().map(GenerateAgentReview::attempt).toList());
    }

    @Test
    void aLapsedMergeIsSentAgain() {
        results.planned(planned(List.of("security"), false));
        results.answered(answer("security", 1));

        sweeper.sweep(NOW.plusSeconds(10));
        assertEquals(1, merges().size(), "within its lease the merge is not sent again");
        sweeper.sweep(NOW.plusSeconds(AgentFanOutStore.MERGE_LEASE_SECONDS));

        assertEquals(2, merges().size());
    }

    @Test
    void anEarlierRunsRowIsClosed() {
        results.planned(planned(List.of("security"), false));
        run = 2;

        sweeper.sweep(NOW.plusSeconds(3600));

        assertTrue(fanOut.rows.isEmpty());
        assertTrue(merges().isEmpty() && failures.isEmpty(), "an earlier run neither posts nor fails the review");
    }

    /**
     * Mole's finding (review of PR #502, issue #503): the run is the lifecycle's round, so a ledger read that fails
     * during run 2 (ReviewRuns then answers run 1) can no longer make run 2 look stale and close its fan-out for good.
     */
    @Test
    void aLaterRunsRowStaysOpenWhileItIsCurrent() {
        run = 2;
        results.planned(new AgentsPlanned(REVIEW_ID, PR, COMMIT, 2, List.of("security"), false, List.of(), null,
                "TEST-context", new ReviewAgents(2, ReviewDepth.THOROUGH, 4)));

        sweeper.sweep(NOW.plusSeconds(10));

        assertFalse(fanOut.rows.isEmpty(), "run 2's fan-out stays open");
        assertEquals(1, sent.size(), "its agent was sent, once");
    }

    @Test
    void aFailedSendLeavesTheRow() {
        sendFailure = new IllegalStateException("TEST broker down");
        assertThrows(IllegalStateException.class, () -> results.planned(planned(List.of("security"), false)));

        sweeper.sweep(NOW.plusSeconds(30));
        assertFalse(fanOut.rows.isEmpty(), "the row stays for the next sweep");
        assertTrue(sent.isEmpty());
        sendFailure = null;
        sweeper.sweep(NOW.plusSeconds(60));

        assertEquals(1, sent.size(), "the entry was never marked sent, so the next sweep sends it");
    }
}
