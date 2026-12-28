package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When a failing round gets a restart, which number it is, and when its series is over. */
class ReviewRestartsTest extends RestartFakes {

    @Test
    void theFirstFailureIsRestartOneAfterOneInterval() {
        ReviewRestart scheduled = schedule(HEAD).orElseThrow();
        assertEquals(restart(1, 1, State.SCHEDULED), scheduled);
        assertEquals(scheduled, store.row);
        assertEquals(List.of("ReviewRestartScheduled"), history);
    }

    /** A restarted round that fails again continues the count and the window; so does a revived skip between them. */
    @Test
    void aRoundStartedByARestartOrARevivalContinuesTheSeries() {
        for (String trigger : List.of(RestartReview.TRIGGER, ReviveReview.TRIGGER)) {
            store.row = restart(1, 1, State.STARTED);
            state = reviewing(HEAD, 2, trigger);
            now = NOW.plus(Duration.ofMinutes(20));
            ReviewRestart next = schedule(HEAD).orElseThrow();
            assertEquals(2, next.number(), trigger);
            assertEquals(NOW, next.since(), trigger);
            assertEquals(now.plus(Duration.ofMinutes(15)), next.dueAt(), trigger);
        }
    }

    @Test
    void aPushOrAReRunStartsANewSeries() {
        store.row = restart(1, 3, State.STARTED);
        state = reviewing(HEAD, 2, "rerun");
        assertEquals(1, schedule(HEAD).orElseThrow().number());

        store.row = restart(1, 3, State.STARTED);
        state = reviewing(NEXT_HEAD, 2, RestartReview.TRIGGER);
        assertEquals(1, schedule(NEXT_HEAD).orElseThrow().number(), "another head");
    }

    @Test
    void pastTheMaximumTheSeriesEnds() {
        store.row = restart(3, 3, State.STARTED);
        state = reviewing(HEAD, 4, RestartReview.TRIGGER);
        assertTrue(schedule(HEAD).isEmpty());
        assertEquals(State.ENDED, store.row.state());
        assertEquals(EndReason.MAXIMUM, store.reason);
        assertEquals(4, store.row.round(), "the page reads the ended row of the round that failed");
    }

    @Test
    void aRestartDuePastTheWindowIsNotMade() {
        store.row = restart(1, 1, State.STARTED);
        state = reviewing(HEAD, 2, RestartReview.TRIGGER);
        now = NOW.plus(Duration.ofHours(24)).minus(Duration.ofMinutes(15));
        assertTrue(schedule(HEAD).isPresent(), "due exactly at the window's end");

        store.row = restart(1, 1, State.STARTED);
        now = now.plusSeconds(1);
        assertTrue(schedule(HEAD).isEmpty());
        assertEquals(EndReason.WINDOW, store.reason);
    }

    @Test
    void nothingIsScheduledWhileSwitchedOffOrUnreadable() {
        values = Optional.of(new AutomaticRestart(true, false, 15, 24, 3));
        assertTrue(schedule(HEAD).isEmpty());
        values = Optional.empty();
        assertTrue(schedule(HEAD).isEmpty());
        assertNull(store.row);
    }

    @Test
    void onlyTheRoundInProgressOnThatHeadIsScheduled() {
        assertTrue(schedule(NEXT_HEAD).isEmpty(), "another head");
        state = failed(HEAD, 1);
        assertTrue(schedule(HEAD).isEmpty(), "already ended");
        assertNull(store.row);
    }

    /** A crash after the row and before the aggregate's end redelivers the failure: the same restart, not the next one. */
    @Test
    void aRedeliveredFailureKeepsItsRestart() {
        ReviewRestart first = schedule(HEAD).orElseThrow();
        now = NOW.plusSeconds(60);
        assertEquals(Optional.of(first), schedule(HEAD));
        assertEquals(first, store.row);
    }

    /** The review must still end as failed. */
    @Test
    void aStoreFailureIsNeverThrown() {
        store.failure = new IllegalStateException("TEST-unreachable");
        assertTrue(schedule(HEAD).isEmpty());
    }

    @Test
    void onlyAScheduledRestartIsCancelled() {
        assertFalse(restarts().cancel(REVIEW_ID), "none");
        store.row = restart(1, 1, State.STARTING);
        assertFalse(restarts().cancel(REVIEW_ID), "already starting");
        store.row = restart(1, 1, State.SCHEDULED);
        assertTrue(restarts().cancel(REVIEW_ID));
        assertEquals(EndReason.CANCELLED, store.reason);
    }

    /** A forge that asks for a longer wait than the interval gets it; a shorter one changes nothing. */
    @Test
    void aRestartWaitsAtLeastAsLongAsTheForgeAsks() {
        assertEquals(NOW.plus(Duration.ofHours(1)),
                restarts().schedule(REVIEW_ID, HEAD, Duration.ofHours(1)).orElseThrow().dueAt());
        assertEquals(NOW.plus(Duration.ofHours(1)), store.row.dueAt());

        store.row = null;
        assertEquals(NOW.plus(Duration.ofMinutes(15)),
                restarts().schedule(REVIEW_ID, HEAD, Duration.ofMinutes(1)).orElseThrow().dueAt());
    }

    /** A review that ended before the correction: its last round gets the restart it never had, once. */
    @Test
    void anEndedRoundWithoutARestartGetsOne() {
        state = failed(HEAD, 6);
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, 5), "a later round failed, and nothing is known about it");
        assertTrue(restarts().scheduleEndedRound(REVIEW_ID, state.round()));
        assertEquals(restart(6, 1, State.SCHEDULED), store.row);
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, state.round()), "the next start finds it scheduled");
        assertEquals(List.of("ReviewRestartScheduled"), history, "and says nothing a second time");

        store.row = restart(6, 1, State.ENDED);
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, state.round()), "a person cancelled it, or it is over");
        assertEquals(State.ENDED, store.row.state());
    }

    /** The failed round was itself a restart: the maximum still counts the ones before it. */
    @Test
    void anEndedRoundOfASeriesKeepsItsCount() {
        store.row = restart(3, 3, State.STARTED);
        state = endedRestart(HEAD, 4);
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, state.round()));
        assertEquals(EndReason.MAXIMUM, store.reason);
    }

    @Test
    void anEndedRoundIsNotScheduledWhileSwitchedOffOrInProgress() {
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, state.round()), "in progress");
        state = failed(HEAD, 6);
        values = Optional.of(new AutomaticRestart(true, false, 15, 24, 3));
        assertFalse(restarts().scheduleEndedRound(REVIEW_ID, state.round()), "switched off");
        assertNull(store.row);
    }

    private Optional<ReviewRestart> schedule(String head) {
        return restarts().schedule(REVIEW_ID, head, Duration.ZERO);
    }

    private ReviewRestarts restarts() {
        ReviewRestarts restarts = new ReviewRestarts();
        restarts.store = store;
        restarts.settings = settings();
        restarts.lifecycle = lifecycle();
        restarts.projection = projection();
        restarts.clock = clock();
        return restarts;
    }
}
