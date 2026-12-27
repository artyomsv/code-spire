package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the report of a run that a stop cut says about the branch. */
class StoppedRunFactsTest {

    private static final String RUN = "TEST-run";

    private final List<String> order = new ArrayList<>();

    private final List<RunResult> reported = new ArrayList<>();

    private final ReadOnlyRunShutdown shutdown = shutdown();

    private ReadOnlyRunShutdown shutdown() {
        ReadOnlyRunShutdown bean = new ReadOnlyRunShutdown();
        bean.registry = new RunRegistry();
        bean.runtime = new WatchdogFixture.ListingRuntime();
        bean.results = new WatchdogFixture.Reporter(reported);
        bean.leases = new RunDispatcherTest.FakeLeases(order);
        bean.claims = new RunDispatcherTest.FakeClaims(order);
        bean.deadline = new StopDeadline();
        bean.deadline.budget = Duration.ZERO;
        return bean;
    }

    /** Without it the page of a fix that was cut says that nobody knows, and a person must look at the branch first. */
    @Test
    void theReportOfAStoppedRunSaysThatNothingWasPushed() {
        shutdown.registry.begin(RUN);
        shutdown.registry.register(RUN, "TEST-harness", new RunHandle(RUN, "TEST-unit"), RunNotes.IGNORING);

        shutdown.stop(null);

        assertEquals(Boolean.FALSE, ((RunResult.RunFailed) reported.getFirst()).facts().pushed());
    }
}
