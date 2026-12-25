package dev.codespire.runtime.k8s;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;

/** The most that {@link UnitTeardown} waits in one run, for each kind of run. */
final class RemovalTimes {

    private RemovalTimes() {
    }

    /** Only a unit that writes to the claim waits for its clone's credential to go. A held build is parked, not destroyed. */
    static Duration of(LaneWork work) {
        return switch (work) {
            case DRAFT -> UnitTeardown.DESTROY_WAIT;
            case PUSHING_RUN -> UnitTeardown.DROP_FETCH_SECRET.plus(UnitTeardown.DESTROY_WAIT);
            case HELD_BUILD, CONTINUED_BUILD -> UnitTeardown.DROP_FETCH_SECRET.plus(UnitTeardown.PARK_WAIT);
        };
    }
}
