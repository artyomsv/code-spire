package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** A worker died while the publisher pod of its run was at work. */
class OrphanWatchdogPublicationTest {

    private static final String RUN = "TEST-run-published";

    private static final class PublishingRuntime extends WatchdogFixture.ListingRuntime {
        PublishEnd end = PublishEnd.running();

        @Override
        public PublishEnd abandonedPublication(RunHandle handle, Consumer<String> lines) {
            if (end.state() == PublishEnd.State.ENDED) {
                lines.accept("{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}");
            }
            return end;
        }
    }

    private final PublishingRuntime runtime = new PublishingRuntime();

    private final WatchdogFixture watchdog = new WatchdogFixture(runtime,
            new RunDispatcherTest.FakeClaims(new ArrayList<>()));

    @Test
    void itsUnitIsLeftWhileItWorksAndThenItsPushIsReportedOnce() {
        runtime.units.add(new RunHandle(RUN, "TEST-unit"));
        watchdog.leases.abandoned(RUN);

        watchdog.sweep();
        assertEquals(List.of(), watchdog.reported);
        assertEquals(1, runtime.units.size(), "the publisher still reads this unit's disk");

        runtime.end = PublishEnd.ended();
        watchdog.sweep();
        watchdog.sweep();

        assertEquals(1, watchdog.reported.size());
        assertEquals("refs/heads/spire/TEST",
                assertInstanceOf(RunResult.RunFinished.class, watchdog.reported.getFirst()).pushedRef());
        assertEquals(List.of(), runtime.units);
    }
}
