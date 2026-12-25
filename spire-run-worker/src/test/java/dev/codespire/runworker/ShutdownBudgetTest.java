package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A stopping worker ends within its budget, whatever the broker does (artyomsv/code-spire#555). */
class ShutdownBudgetTest {

    private static final String RUN_A = "TEST-run-a";

    private static final String RUN_B = "TEST-run-b";

    private static final String REAPED = "/" + OrphanWatchdog.REAP_SLOT;

    /** The broker's own wait: one report waited for one after another would take this per run. */
    private static final long ACK_SECONDS = 30;

    private static final Duration SMALL = Duration.ofMillis(300);

    private static final Duration BUDGET = Duration.ofSeconds(3);

    /** More than one budget and less than two: a wait that starts the budget over runs past it. */
    private static final Duration ONE_BUDGET_AND_A_HALF = BUDGET.plus(BUDGET.dividedBy(2));

    private static final Duration MARGIN = Duration.ofSeconds(5);

    private final List<RunResult> reported = new ArrayList<>();

    private final RunRegistry registry = new RunRegistry();

    private final WatchdogFixture.Reporter reporter = new WatchdogFixture.Reporter(reported);

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(new ArrayList<>());

    private final ReadOnlyRunShutdown shutdown = shutdown();

    private ReadOnlyRunShutdown shutdown() {
        ReadOnlyRunShutdown bean = new ReadOnlyRunShutdown();
        bean.deadline = new StopDeadline();
        bean.registry = registry;
        bean.runtime = new WatchdogFixture.ListingRuntime();
        bean.results = reporter;
        bean.leases = new RunDispatcherTest.FakeLeases(new ArrayList<>());
        bean.claims = claims;
        reporter.ackSeconds = ACK_SECONDS;
        return bean;
    }

    private void running(String runId) {
        registry.begin(runId);
        registry.register(runId, "TEST-harness", new RunHandle(runId, "TEST-unit-of-" + runId), RunNotes.IGNORING);
    }

    private boolean stopsWithin(Duration limit) throws InterruptedException {
        Thread stop = Thread.ofPlatform().daemon().start(() -> shutdown.stop(null));
        return stop.join(limit);
    }

    private Set<String> sentRuns() {
        return reported.stream().map(RunResult::runId).collect(Collectors.toSet());
    }

    @Test
    void aBrokerThatNeverAnswersDoesNotHoldTheStopPastItsBudget() throws InterruptedException {
        running(RUN_A);
        running(RUN_B);
        reporter.acksAfter = Integer.MAX_VALUE;
        shutdown.deadline.budget = SMALL;

        assertTrue(stopsWithin(SMALL.plus(MARGIN)), "a cluster kills a worker that outlives its grace period");
        assertEquals(Set.of(RUN_A, RUN_B), sentRuns(), "every report is sent, answered or not");
        assertFalse(claims.taken.contains(RUN_A + REAPED), "an unanswered report leaves the run to the watchdog");
    }

    @Test
    void everyReportIsSentBeforeAnyIsAwaited() throws InterruptedException {
        running(RUN_A);
        running(RUN_B);
        reporter.acksAfter = 2;
        shutdown.deadline.budget = BUDGET;

        assertTrue(stopsWithin(BUDGET.plus(MARGIN)));
        assertTrue(claims.taken.contains(RUN_A + REAPED), "the first report waited alone and spent the whole budget");
        assertTrue(claims.taken.contains(RUN_B + REAPED));
    }

    @Test
    void theWaitForARunsOwnReportGetsOnlyTheTimeLeft() throws InterruptedException {
        registry.begin(RUN_B);
        registry.answer(RUN_B);
        running(RUN_A);
        reporter.acksAfter = Integer.MAX_VALUE;
        shutdown.deadline.budget = BUDGET;

        assertTrue(stopsWithin(ONE_BUDGET_AND_A_HALF), "the wait for its own report started the budget over");
    }

    @Test
    void aBrokerThatAnswersHasEveryRunRecorded() throws InterruptedException {
        running(RUN_A);
        running(RUN_B);
        shutdown.deadline.budget = SMALL;

        assertTrue(stopsWithin(SMALL.plus(MARGIN)));
        assertEquals(Set.of(RUN_A, RUN_B), sentRuns());
        assertEquals(Set.of(RUN_A + REAPED, RUN_B + REAPED), claims.taken);
    }

    @Test
    void aZeroBudgetIsRefusedAtStartup() {
        shutdown.deadline.budget = Duration.ZERO;

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> shutdown.check(null));
        assertTrue(refused.getMessage().contains("SPIRE_RUN_SHUTDOWN_BUDGET"), refused.getMessage());
    }

    @Test
    void aNegativeBudgetIsRefusedAtStartup() {
        shutdown.deadline.budget = SMALL.negated();

        assertThrows(IllegalStateException.class, () -> shutdown.check(null));
    }

    /** The other half: without it the refusal could be unconditional. */
    @Test
    void aPositiveBudgetStarts() {
        shutdown.deadline.budget = SMALL;

        shutdown.check(null);
    }
}
