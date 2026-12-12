package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What each state of the settings lets the sweep start, finish and end. */
class ReviewRestartSweepTest extends RestartFakes {

    private final List<ReviewRestart> resumed = new ArrayList<>();
    private RuntimeException failure;
    private Optional<AutomaticRestart> given;

    @Test
    void aScheduledRestartIsClaimedAndStarted() {
        store.row = restart(1, 1, State.SCHEDULED);
        sweep().sweep();
        assertEquals(List.of(restart(1, 1, State.STARTING)), resumed);
    }

    @Test
    void switchedOffTheScheduledRestartEndsAndItsPageIsRefreshed() {
        values = Optional.of(new AutomaticRestart(true, false, 15, 24, 3));
        store.row = restart(1, 1, State.SCHEDULED);
        sweep().sweep();
        assertTrue(resumed.isEmpty());
        assertEquals(EndReason.SWITCHED_OFF, store.reason);
        assertEquals(1, touches);
    }

    @Test
    void unreadableSettingsStartNothingAndEndNothing() {
        values = Optional.empty();
        store.row = restart(1, 1, State.SCHEDULED);
        sweep().sweep();
        assertTrue(resumed.isEmpty());
        assertEquals(State.SCHEDULED, store.row.state());
    }

    /** Its round may already be accepted: leaving it would leave the review reviewing for good. */
    @Test
    void aClaimedRestartIsLookedAtWhateverTheSettingsSay() {
        for (Optional<AutomaticRestart> now : List.of(Optional.<AutomaticRestart>empty(),
                Optional.of(new AutomaticRestart(true, false, 15, 24, 3)))) {
            values = now;
            resumed.clear();
            store.row = restart(1, 1, State.STARTING);
            sweep().sweep();
            assertEquals(1, resumed.size(), now.toString());
            assertEquals(now, given, "the settings as they are, never a default in their place");
        }
    }

    @Test
    void aFailedStartNeverStopsTheSweep() {
        failure = new IllegalStateException("TEST-unreachable");
        store.row = restart(1, 1, State.SCHEDULED);
        sweep().sweep();
        assertEquals(State.STARTING, store.row.state(), "claimed, so it is due again after its lease");
    }

    private ReviewRestartSweep sweep() {
        ReviewRestartSweep sweep = new ReviewRestartSweep();
        sweep.store = store;
        sweep.settings = settings();
        sweep.projection = projection();
        sweep.restart = new FailedReviewRestart() {
            @Override
            public void resume(ReviewRestart starting, AutomaticRestart now) {
                resumed.add(starting);
                given = Optional.of(now);
                if (failure != null) throw failure;
            }

            @Override
            public void resumeWithoutSettings(ReviewRestart starting) {
                resumed.add(starting);
                given = Optional.empty();
            }
        };
        return sweep;
    }
}
