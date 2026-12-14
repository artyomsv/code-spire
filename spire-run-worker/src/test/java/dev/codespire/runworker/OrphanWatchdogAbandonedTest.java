package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The sweep over units whose worker died while their agents still ran (M5-AC-12). */
class OrphanWatchdogAbandonedTest {

    private static final String STOPPED = "TEST-the agent was stopped";

    /** {@code salvage} waits for the agent's wall clock on a real arm, so the sweep must never reach it. */
    private static final class AbandonedRuntime extends WatchdogFixture.ListingRuntime {

        @Override
        public Finalization salvage(RunHandle handle) {
            throw new AssertionError("the sweep waited for " + handle.runId());
        }

        @Override
        public Finalization salvageAbandoned(RunHandle handle) {
            return Finalization.vanished(STOPPED);
        }
    }

    private final AbandonedRuntime runtime = new AbandonedRuntime();

    private final WatchdogFixture watchdog = new WatchdogFixture(runtime,
            new RunDispatcherTest.FakeClaims(new ArrayList<>()));

    private void abandoned(String runId) {
        runtime.units.add(new RunHandle(runId, "TEST-unit-of-" + runId));
        watchdog.leases.abandoned(runId);
    }

    @Test
    void anAbandonedUnitIsReportedOnceAndRemovedInOneSweep() {
        abandoned("TEST-run-a");

        watchdog.sweep();
        watchdog.sweep();

        assertEquals(1, watchdog.reported.size());
        RunResult.RunFailed failed = (RunResult.RunFailed) watchdog.reported.getFirst();
        assertEquals(RunFailureCause.SANDBOX_LOST.name(), failed.cause());
        assertEquals("its sandbox outlived the control plane and held no result (" + STOPPED + "); it was removed",
                failed.detail());
        assertEquals(List.of(), runtime.units);
        assertEquals(List.of("TEST-run-a"), watchdog.leases.released);
    }

    @Test
    void oneSlowUnitDoesNotHoldTheNextOne() {
        abandoned("TEST-run-a");
        abandoned("TEST-run-b");

        watchdog.sweep();

        assertEquals(2, watchdog.reported.size());
        assertEquals(List.of(), runtime.units);
    }
}
