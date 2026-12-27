package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The drain of the run worker counts these, so each kind of run has its own number here. */
class RemovalTimesTest {

    @Test
    void aRunThatOnlyReadsWaitsForItsUnitToGo() {
        assertEquals(Duration.ofSeconds(120), RemovalTimes.of(LaneWork.DRAFT));
    }

    @Test
    void aRunThatPushesFirstWaitsForTheCredentialOfItsClone() {
        assertEquals(Duration.ofSeconds(10 + 120), RemovalTimes.of(LaneWork.PUSHING_RUN));
    }

    @Test
    void aHeldBuildIsParkedAndNotDestroyed() {
        assertEquals(Duration.ofSeconds(10 + 60), RemovalTimes.of(LaneWork.HELD_BUILD));
        assertEquals(Duration.ofSeconds(10 + 60), RemovalTimes.of(LaneWork.CONTINUED_BUILD));
    }
}
