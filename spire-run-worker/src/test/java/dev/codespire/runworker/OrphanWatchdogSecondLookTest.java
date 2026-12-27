package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A unit that was listed and has no lease (artyomsv/code-spire#679). Another worker may have ended its run between the two
 * looks, and that run has its result already.
 */
class OrphanWatchdogSecondLookTest {

    private static final RunHandle UNIT = new RunHandle("TEST-run", "TEST-unit");

    /** What the arm lists after the first look. */
    private Supplier<List<RunHandle>> later = () -> List.of(UNIT);

    private final WatchdogFixture.ListingRuntime runtime = new WatchdogFixture.ListingRuntime() {
        private int looks;

        @Override
        public List<RunHandle> discoverUnits() {
            looks++;
            return looks == 1 ? List.of(UNIT) : later.get();
        }
    };

    private final WatchdogFixture watchdog = new WatchdogFixture(runtime, new RunDispatcherTest.FakeClaims(new ArrayList<>()));

    @Test
    void aRunThatEndedMeanwhileIsNotReportedAsLost() {
        later = List::of;

        watchdog.sweep();

        assertNothingHappened();
    }

    @Test
    void aUnitThatIsStillThereIsReclaimed() {
        watchdog.sweep();

        assertEquals(List.of("TEST-run"), watchdog.reported.stream().map(RunResult::runId).toList());
        assertEquals(List.of(UNIT), runtime.destroyed);
    }

    @Test
    void aSecondLookThatFailsLeavesTheUnitForTheNextSweep() {
        later = () -> {
            throw new IllegalStateException("TEST daemon away");
        };

        watchdog.sweep();

        assertNothingHappened();
    }

    private void assertNothingHappened() {
        assertEquals(List.of(), watchdog.reported);
        assertEquals(List.of(), runtime.lifecycle);
        assertEquals(List.of(), watchdog.leases.released);
    }
}
