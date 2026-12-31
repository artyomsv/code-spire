package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.review.checks.AutomaticReviewGate;
import dev.codespire.orchestrator.review.checks.RevivalHeader;
import dev.codespire.orchestrator.review.checks.RevivedHeadClaims;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A claimed restart makes exactly one round, is put off or ended by its gates, and is finished after a crash. */
class FailedReviewRestartTest extends RestartFakes {

    private static final AutomaticRestart SWITCHED_OFF = new AutomaticRestart(true, false, 15, 24, 3);

    private final RecordingStarts starts = new RecordingStarts();
    private final List<String> cleared = new ArrayList<>();
    private final List<String> headers = new ArrayList<>();
    private Optional<AutomaticReviewGate.Refusal> refusal = Optional.empty();
    private boolean hasAccount = true;
    private boolean untrusted;

    @BeforeEach
    void aFailedReviewWithAClaimedRestart() {
        state = failed(HEAD, 1);
        store.row = restart(1, 1, State.STARTING);
        now = store.row.dueAt();
    }

    @Test
    void oldPostRestartEndsBeforeClearingAnyClaims() {
        state = state.withFailurePhase("post-comments");
        resume();
        assertEquals(EndReason.MOVED_ON, store.reason);
        assertTrue(cleared.isEmpty());
        assertTrue(fetches.isEmpty());
    }

    @Test
    void theFailedHeadIsReviewedAgainInANewRound() {
        untrusted = true;
        resume();
        assertTrue(state.isReviewing());
        assertEquals(2, state.round());
        assertEquals(RestartReview.TRIGGER, state.runTrigger());
        assertEquals(1, fetches.size());
        assertEquals(HEAD, fetches.getFirst().commit());
        assertTrue(fetches.getFirst().untrustedPullRequest(), "a fork stays marked");
        assertEquals(List.of(HEAD), cleared, "else the worker drops the new round as already done");
        assertEquals(List.of("2: Round 1 failed; automatic restart 1 of 3."), headers);
        assertEquals(State.STARTED, store.row.state());
        assertEquals(List.of("ReviewRestarted"), history);
    }

    @Test
    void aClaimantThatLostItsLeaseCannotSendTheRoundAgain() {
        ReviewRestart stale = store.row;
        store.row = new ReviewRestart(stale.failure(), stale.number(), stale.since(),
                stale.dueAt().plus(ReviewRestartStore.CLAIM_LEASE), State.STARTING);
        restart().resume(stale, AutomaticRestart.DEFAULT);
        assertTrue(recorded.isEmpty());
        resume();
        restart().resumeWithoutSettings(stale);
        assertEquals(1, fetches.size());
        assertEquals(List.of("ReviewRestarted"), history);
    }

    @Test
    void aRepositoryThatWaitsForChecksWaits() {
        starts.waits = true;
        resume();
        assertTrue(fetches.isEmpty());
        assertEquals(1, starts.waitsRegistered);
        assertEquals(1, starts.waitsBegun);
        assertEquals(State.STARTED, store.row.state());
    }

    @Test
    void aReviewThatMovedOnEndsTheSeriesWithNoRound() {
        state = reviewing(HEAD, 2, "rerun");
        resume();
        assertEquals(EndReason.MOVED_ON, store.reason);
        assertTrue(recorded.isEmpty(), "the aggregate is never asked: " + recorded);
        assertTrue(fetches.isEmpty());
        assertTrue(cleared.isEmpty(), "the running round keeps its claims");
    }

    @Test
    void aRefusalThatCanChangePutsTheRestartOffAndKeepsItsNumber() {
        refusal = Optional.of(new AutomaticReviewGate.Refusal("TEST-observe", false));
        resume();
        assertEquals(restart(1, 1, State.SCHEDULED), store.row);
        assertEquals(Duration.ofMinutes(15), store.putOffBy);
        assertTrue(recorded.isEmpty());
    }

    @Test
    void aLastingRefusalEndsTheSeries() {
        refusal = Optional.of(new AutomaticReviewGate.Refusal("TEST-closed", true));
        resume();
        assertEquals(EndReason.MOVED_ON, store.reason);
        assertTrue(recorded.isEmpty());
    }

    @Test
    void withNoReviewerAccountItIsPutOff() {
        hasAccount = false;
        resume();
        assertEquals(State.SCHEDULED, store.row.state());
        assertTrue(recorded.isEmpty());
    }

    @Test
    void anUnsettledRoundCannotKeepItsClaimPastTheWindow() {
        state = reviewing(HEAD, 1, null);
        now = NOW.plus(Duration.ofHours(24));
        resume();
        assertEquals(EndReason.WINDOW, store.reason);
        assertTrue(recorded.isEmpty());
    }

    @Test
    void aRestartPutOffPastItsWindowEnds() {
        hasAccount = false;
        now = NOW.plus(Duration.ofHours(24));
        resume();
        assertEquals(EndReason.WINDOW, store.reason);
    }

    /** The settings may have changed since the failure: the maximum and the window are read again at the start. */
    @Test
    void aLoweredMaximumAndAnOverdueRestartAreNotStarted() {
        store.row = restart(1, 2, State.STARTING);
        restart().resume(store.row, new AutomaticRestart(true, true, 15, 24, 1));
        assertEquals(EndReason.MAXIMUM, store.reason);

        store.row = restart(1, 1, State.STARTING);
        now = NOW.plus(Duration.ofHours(24)).plus(Duration.ofMinutes(16));
        resume();
        assertEquals(EndReason.WINDOW, store.reason);
        assertTrue(recorded.isEmpty());
    }

    /** A crash after the aggregate accepted the round: the next claim sends that round, and makes no other. */
    @Test
    void anAcceptedRoundWhoseStartWasLostIsStartedOnce() {
        starts.afterAcceptance = () -> {
            throw new IllegalStateException("TEST-crash");
        };
        assertThrows(IllegalStateException.class, this::resume);
        assertEquals(State.STARTING, store.row.state());
        resume();
        assertEquals(2, state.round());
        assertEquals(1, fetches.size());
        assertEquals(State.STARTED, store.row.state());
    }

    /** A claim left before the aggregate was asked (a crash, a failed read) starts nothing once restarts are off. */
    @Test
    void aClaimNeverAcceptedIsNotStartedWhileRestartsAreSwitchedOff() {
        values = Optional.of(SWITCHED_OFF);
        resume();
        assertEquals(EndReason.SWITCHED_OFF, store.reason);
        assertTrue(recorded.isEmpty(), "the aggregate is never asked for a paid round: " + recorded);
        assertTrue(fetches.isEmpty());
    }

    @Test
    void aClaimNeverAcceptedWaitsWhileTheSettingsCannotBeRead() {
        values = Optional.empty();
        resume();
        assertEquals(State.STARTING, store.row.state(), "claimed, so it is looked at again after its lease");
        assertTrue(recorded.isEmpty(), recorded.toString());
        assertTrue(fetches.isEmpty());
    }

    /** Its round is already the review's current one: leaving it would leave the review reviewing for good. */
    @Test
    void anAcceptedRoundIsFinishedWhateverTheSettingsSay() {
        for (Optional<AutomaticRestart> settings : List.of(Optional.<AutomaticRestart>empty(), Optional.of(SWITCHED_OFF))) {
            values = settings;
            fetches.clear();
            store.row = restart(1, 1, State.STARTING);
            state = reviewing(HEAD, 2, RestartReview.TRIGGER);
            resume();
            assertEquals(1, fetches.size(), settings.toString());
            assertEquals(State.STARTED, store.row.state());
        }
    }

    /** The start mode fixed at admission is kept, whatever the repository says now. */
    @Test
    void aLostWaitIsRecoveredAsAWait() {
        starts.waits = true;
        starts.afterAcceptance = () -> {
            throw new IllegalStateException("TEST-crash");
        };
        assertThrows(IllegalStateException.class, this::resume);
        starts.waits = false;
        resume();
        assertEquals(1, starts.waitsRegistered);
        assertTrue(fetches.isEmpty(), "no start skips the wait");
        assertEquals(State.STARTED, store.row.state());
    }

    /** Without an account the accepted round waits for the next claim; ending the row would leave it reviewing. */
    @Test
    void anAcceptedRoundWithNoAccountStaysClaimed() {
        state = reviewing(HEAD, 2, RestartReview.TRIGGER);
        hasAccount = false;
        resume();
        assertEquals(State.STARTING, store.row.state());
    }

    @Test
    void aPushAfterTheAcceptanceIsNeverSentTheOldHead() {
        starts.afterAcceptance = () -> state = reviewing(NEXT_HEAD, 3, "UPDATED");
        resume();
        assertTrue(fetches.isEmpty());
        assertEquals(State.STARTED, store.row.state());
    }

    private void resume() {
        if (values.isPresent()) {
            restart().resume(store.row, values.orElseThrow());
        } else {
            restart().resumeWithoutSettings(store.row);
        }
    }

    private FailedReviewRestart restart() {
        FailedReviewRestart restart = new FailedReviewRestart();
        restart.store = store;
        restart.projection = projection();
        restart.lifecycle = lifecycle();
        restart.starts = starts;
        restart.clock = clock();
        restart.rounds = new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                return work.get();
            }
        };
        restart.gate = new AutomaticReviewGate() {
            @Override
            public Optional<Refusal> refusal(String reviewId) {
                return refusal;
            }
        };
        restart.credentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return hasAccount ? Optional.of("TEST-packed-scm") : Optional.empty();
            }
        };
        restart.targets = new FixTargets() {
            @Override
            public boolean isUntrustedReview(String reviewId) {
                return untrusted;
            }
        };
        restart.claims = new RevivedHeadClaims() {
            @Override
            public void clear(String reviewId, String head) {
                cleared.add(head);
            }
        };
        restart.header = new RevivalHeader() {
            @Override
            public void start(Round round, String note) {
                headers.add(round.number() + ": " + note);
            }
        };
        return restart;
    }
}
