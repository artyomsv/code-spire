package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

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

        assertEquals(List.of(new FailedAgent("tests", AgentResults.DEADLINE_FAILURE)), merges().getFirst().failed());
        assertEquals(List.of("security"), merges().getFirst().answered());
    }

    /**
     * Review of PR #502, H-1: an entry sent but never answered (its worker stored the answer and died before announcing
     * it) is sent once more near the deadline; the replayed answer is charged once and merged.
     */
    @Test
    void aSilentEntryIsSentOnceMoreBeforeItsDeadline() {
        results.planned(planned(List.of("security"), false));
        long resendAt = 3600 - AgentResults.RESEND_BEFORE_DEADLINE_SECONDS;

        sweeper.sweep(NOW.plusSeconds(resendAt - 1));
        assertEquals(1, sent.size(), "not near the deadline yet");
        sweeper.sweep(NOW.plusSeconds(resendAt));
        sweeper.sweep(NOW.plusSeconds(resendAt + 30));
        results.answered(answer("security", 1)); // the worker's replay of its stored answer

        assertEquals(List.of(1, 1), sent.stream().map(GenerateAgentReview::attempt).toList(), "sent once more, same attempt");
        assertEquals(1, chargedRefs().size(), "the replayed call is charged once");
        assertEquals(List.of("security"), merges().getFirst().answered());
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
