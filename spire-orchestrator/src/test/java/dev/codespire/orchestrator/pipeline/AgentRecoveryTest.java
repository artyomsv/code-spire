package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review of PR #502, H-1, composed: an agent's answer is paid for and stored, its event is lost, the orchestrator is
 * rebuilt over the same fan-out rows (a restart), and the spend gate refuses from then on. At the defaults (deadline
 * 3,600 s, worker timeout 600 s, claim lease 900 s) the sweep replays the stored answer a lease after the deadline,
 * without the gate, before it fails anything: the findings are merged and the call is charged once. The worker is
 * {@link Lane}, a stand-in with {@code AgentReviewWorker}'s claim rules (the modules do not see each other); the worker's
 * own replay is {@code AgentReviewWorkerClaimTest}'s.
 */
class AgentRecoveryTest extends AgentResultsFixture {

    private final Lane lane = new Lane();
    private int delivered;

    /** Both orders. Here the re-send reaches the worker while the call holds its claim, then the answer is stored. */
    @Test
    void aResendHeldByTheCallThenALostAnswerIsRecoveredWithSpendRefused() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(2950); // queued until 2,950 s: the call starts, its claim lives to 3,850 s
        run(2970, 3510); // 3,480 s: the paid re-send, swallowed by the live claim
        assertEquals(2, sent.size());
        spendRefused = true;
        lane.store(); // 3,540 s: stored, then the worker dies before announcing it
        restart();
        run(3540, 6300);

        assertRecovered(2);
    }

    /** The other order: stored long before the re-send, which the gate then refuses; the orchestrator is down to 5,000 s. */
    @Test
    void aLostAnswerStoredBeforeTheResendIsRecoveredAcrossARestart() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(100);
        lane.store();
        spendRefused = true;
        run(120, 3540); // 3,480 s: the paid re-send is refused
        restart();
        run(5000, 6300); // down across the replay's due time (4,500 s): it is sent on the first sweep back

        assertRecovered(1);
    }

    /** Down until the ceiling: the first sweep back replays before it fails anything, so the answer still arrives. */
    @Test
    void theReplayIsSentBeforeTheSweepFailsSilence() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(100);
        lane.store();
        spendRefused = true;
        restart();
        run(3600 + 3 * 900, 3600 + 4 * 900);

        assertRecovered(1);
    }

    /**
     * Review of PR #502, H-1 round 4: the one replay is lost in the lane (acknowledged, then its read failed). A replay
     * is a send, not a delivery: the entry stays silent, so the next sweep a lease later sends another, which answers.
     */
    @Test
    void aLostReplayIsFollowedByAnother() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(100);
        lane.store();
        spendRefused = true;
        lane.lostReplays = 1;
        restart();
        run(4500, 6300);

        assertRecovered(1);
        assertEquals(2, sent.stream().filter(GenerateAgentReview::replayOnly).count(), "4,500 s lost, 5,400 s answered");
    }

    /** Nothing stored (the worker died mid-call): the replays make no call, and the entry fails at the ceiling. */
    @Test
    void anEntryWithNothingStoredStillFails() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(100);
        spendRefused = true;
        run(120, 6270);
        assertTrue(failures.isEmpty(), "replayed at 4,500 s and 5,400 s; the last has a lease to answer");
        run(6300, 6300);

        assertEquals(1, failures.size());
        assertTrue(failures.getFirst().error().contains(AgentResults.DEADLINE_FAILURE), failures.getFirst().error());
        assertEquals(1, lane.calls, "the replays made no call");
        assertEquals(2, sent.stream().filter(GenerateAgentReview::replayOnly).count(), "bounded by the ceiling");
    }

    /** A replay that can never be sent does not hold the review forever: the ceiling fails it. */
    @Test
    void aReplayThatCannotBeSentEndsAtTheCeiling() {
        results.planned(planned(List.of("security"), false));
        deliverFirst(100); // the call never stores
        sendFailure = new IllegalStateException("TEST broker down");
        run(3600, 7170);
        assertTrue(failures.isEmpty());
        run(7200, 7200);

        assertEquals(1, failures.size(), "a lease past the ceiling");
    }

    private void assertRecovered(int paidSends) {
        assertEquals(1, lane.calls, "one paid call");
        assertTrue(failures.isEmpty(), "the review did not fail");
        assertEquals(List.of("security"), merges().getFirst().answered());
        assertTrue(merges().getFirst().failed().isEmpty());
        assertEquals(1, projection.charges.size(), "charged once");
        assertEquals(1, chargedRefs().stream().distinct().count());
        assertEquals(paidSends, sent.stream().filter(command -> !command.replayOnly()).count(), "no paid send refused");
        GenerateAgentReview replay = sent.stream().filter(GenerateAgentReview::replayOnly).findFirst().orElseThrow();
        assertNull(replay.llmCredential(), "a replay carries nothing to pay with");
        assertNull(replay.scmCredential());
    }

    /** A sweep every 30 s from {@code from} to {@code to}; each new command reaches the worker at once. */
    private void run(long from, long to) {
        AgentFanOutSweeper sweeper = sweeper();
        for (long seconds = from; seconds <= to; seconds += 30) {
            sweeper.sweep(at(seconds));
            while (delivered < sent.size()) {
                lane.deliver(sent.get(delivered++), at(seconds));
            }
            lane.answers.forEach(results::answered);
            lane.answers.clear();
        }
    }

    /** The first dispatch reaches the worker {@code seconds} after it was sent (it waited in the lane's queue). */
    private void deliverFirst(long seconds) {
        lane.deliver(sent.get(delivered++), at(seconds));
    }

    /** The orchestrator rebuilt over the same rows, as after a restart; commands already sent stay sent. */
    private void restart() {
        wire();
    }

    private AgentFanOutSweeper sweeper() {
        AgentFanOutSweeper sweeper = new AgentFanOutSweeper();
        sweeper.fanOut = fanOut;
        sweeper.results = results;
        sweeper.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
        return sweeper;
    }

    private static Instant at(long seconds) {
        return NOW.plusSeconds(seconds);
    }

    /**
     * One agent's slot on the review worker, by {@code AgentReviewWorker}'s rules: a replay-only command announces a
     * stored answer or does nothing; a paid one replays a stored answer, makes no call while another holds the claim,
     * answers "expired" when too late to start, and otherwise claims for 900 s and starts the call.
     */
    static final class Lane {
        final List<AgentReviewGenerated> answers = new ArrayList<>();
        Instant claimedAt;
        boolean stored;
        int calls;
        /** Replays the lane loses: acknowledged, then their read or announcement failed. */
        int lostReplays;

        void deliver(GenerateAgentReview command, Instant now) {
            if (command.replayOnly() && lostReplays > 0) {
                lostReplays--;
            } else if (stored) {
                answers.add(answer("security", command.attempt()));
            } else if (command.replayOnly() || (claimedAt != null && now.isBefore(claimedAt.plusSeconds(900)))) {
                return;
            } else if (now.isAfter(command.notAfter().minusSeconds(600))) {
                answers.add(new AgentReviewGenerated(REVIEW_ID, PR, COMMIT, 1, "security", command.attempt(), 0, null,
                        "expired before it started", false));
            } else {
                claimedAt = now;
                calls++;
            }
        }

        /** The call's answer is stored under the claim; its event is lost with the worker. */
        void store() {
            stored = true;
        }
    }
}
