package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The watchdog stops a held build that nobody has in hand. It never removes one, and it reports nothing of it. */
class HeldBuildSweepTest {

    private static final String RUN = "TEST-held";

    private final HeldBuildArm arm = new HeldBuildArm(List.of(RUN), new ArrayList<>());

    private final WatchdogFixture watchdog = new WatchdogFixture(arm, new RunDispatcherTest.FakeClaims(new ArrayList<>()));

    private void assertKeptWithoutAReport() {
        assertEquals(List.of(), arm.destroyed);
        assertEquals(List.of(), arm.events, "its hold was released");
        assertEquals(List.of(), watchdog.reported);
        assertEquals(List.of(), watchdog.leases.released);
    }

    private void assertStoppedOnce() {
        assertEquals(List.of(RUN), arm.cancelled.stream().map(RunHandle::runId).toList());
    }

    @Test
    void aHeldBuildWithNoLeaseIsStoppedAndKept() {
        watchdog.sweep();

        assertStoppedOnce();
        assertKeptWithoutAReport();
    }

    @Test
    void aHeldBuildWithAStaleLeaseIsStoppedAndKept() {
        watchdog.leases.abandoned(RUN);

        watchdog.sweep();

        assertStoppedOnce();
        assertKeptWithoutAReport();
    }

    @Test
    void aHeldBuildThatAnotherWorkerHasIsNotStopped() {
        watchdog.leases.alive(RUN);

        watchdog.sweep();

        assertTrue(arm.cancelled.isEmpty());
        assertKeptWithoutAReport();
    }
}
