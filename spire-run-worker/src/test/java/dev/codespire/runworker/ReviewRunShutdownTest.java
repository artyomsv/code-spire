package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A worker that stops ends its open review runs and answers for each of them once. */
class ReviewRunShutdownTest {

    private static final String RUN_A = "TEST-run-a";

    private static final String RUN_B = "TEST-run-b";

    private static final String REAPED = "/" + OrphanWatchdog.REAP_SLOT;

    private final List<String> order = new ArrayList<>();

    private final List<RunResult> reported = new ArrayList<>();

    private final RunRegistry registry = new RunRegistry();

    private final WatchdogFixture.ListingRuntime runtime = new WatchdogFixture.ListingRuntime();

    private final WatchdogFixture.Reporter reporter = new WatchdogFixture.Reporter(reported);

    private final RunDispatcherTest.FakeLeases leases = new RunDispatcherTest.FakeLeases(order);

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(order);

    private final ReviewRunShutdown shutdown = shutdown();

    private ReviewRunShutdown shutdown() {
        ReviewRunShutdown bean = new ReviewRunShutdown();
        bean.registry = registry;
        bean.runtime = runtime;
        bean.results = reporter;
        bean.leases = leases;
        bean.claims = claims;
        return bean;
    }

    private static RunHandle unitOf(String runId) {
        return new RunHandle(runId, "TEST-unit-of-" + runId);
    }

    private void running(String runId) {
        registry.begin(runId);
        registry.register(runId, "TEST-harness", unitOf(runId), RunNotes.IGNORING);
    }

    private Set<String> reportedRuns() {
        return reported.stream().map(RunResult::runId).collect(Collectors.toSet());
    }

    @Test
    void everyOpenReviewRunIsStoppedAndReported() {
        running(RUN_A);
        running(RUN_B);

        shutdown.stop(null);

        assertEquals(Set.of(unitOf(RUN_A), unitOf(RUN_B)), Set.copyOf(runtime.cancelled));
        assertEquals(2, reported.size());
        assertEquals(Set.of(RUN_A, RUN_B), reportedRuns());
        RunResult.RunFailed failed = (RunResult.RunFailed) reported.getFirst();
        assertEquals(RunFailureCause.WORKER_FAILED.name(), failed.cause());
        assertTrue(failed.retryable());
        assertTrue(failed.detail().startsWith("worker_stopped: "), failed.detail());
    }

    @Test
    void aRunStillBeingCreatedIsStoppedThroughItsDiscoveredUnit() {
        registry.begin(RUN_A);
        runtime.units.addAll(List.of(unitOf(RUN_A), unitOf(RUN_B)));

        shutdown.stop(null);

        assertEquals(List.of(unitOf(RUN_A)), runtime.cancelled, "only this worker's own unit");
        assertEquals(Set.of(RUN_A), reportedRuns());
    }

    @Test
    void aRunThatAlreadyAnsweredIsNotReportedAgain() {
        running(RUN_A);
        registry.answer(RUN_A);

        shutdown.stop(null);

        assertEquals(List.of(), reported);
        assertEquals(List.of(), runtime.cancelled);
    }

    @Test
    void aReportedRunIsLeftForTheNextSweepToRemoveInSilence() {
        running(RUN_A);

        shutdown.stop(null);

        assertTrue(leases.preserved);
        assertTrue(claims.taken.contains(RUN_A + REAPED));
    }

    @Test
    void anUnpublishedReportLeavesTheLeaseToAge() {
        running(RUN_A);
        reporter.publishes = false;

        shutdown.stop(null);

        assertFalse(leases.preserved, "the watchdog would remove the unit and never report the run");
        assertFalse(claims.taken.contains(RUN_A + REAPED));
    }

    @Test
    void oneUnitThatCannotBeStoppedDoesNotHoldTheOthers() {
        running(RUN_A);
        running(RUN_B);
        runtime.cancelFails = new IllegalStateException("TEST-refused");

        shutdown.stop(null);

        assertEquals(2, runtime.cancelled.size());
        assertEquals(Set.of(RUN_A, RUN_B), reportedRuns());
    }

    // ---- with the lane that runs a review ----

    private final RunDispatcherTest.FakeLauncher launcher = new RunDispatcherTest.FakeLauncher(order);

    private final RunDispatcherTest.FakeEmitter results = new RunDispatcherTest.FakeEmitter();

    private RunDispatcherTest.Delivery deliverReview() {
        ReviewRunDispatcher lane = new ReviewRunDispatcher();
        lane.claims = claims;
        lane.runtime = runtime;
        lane.launcher = launcher;
        lane.results = results;
        lane.leases = leases;
        lane.registry = registry;
        lane.failures = RunLauncherTest.failuresWith(null);
        lane.resultAckSeconds = 1;
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(order);
        RunCommand review = ReviewRunDispatcherTest.REVIEW;
        lane.onCommand(delivery.of(review)).toCompletableFuture().join();
        return delivery;
    }

    @Test
    void theRunsOwnThreadSaysNothingAfterTheShutdownAnswered() {
        launcher.onLaunch = () -> shutdown.stop(null);

        deliverReview();

        assertEquals(1, reported.size());
        assertEquals(List.of("RunStarted"), results.sent.stream().map(r -> r.getClass().getSimpleName()).toList());
    }

    @Test
    void aReviewThatFinishedBeforeTheStopIsTheOnlyResult() {
        deliverReview();

        shutdown.stop(null);

        assertEquals(List.of(), reported);
        assertEquals("RunReviewArtifact", results.sent.getLast().getClass().getSimpleName());
    }

    @Test
    void aStoppingWorkerTakesNoNewRun() {
        shutdown.stop(null);

        RunDispatcherTest.Delivery delivery = deliverReview();

        assertFalse(delivery.acked, "an acked record is never given to the next worker");
        assertEquals(Set.of(), claims.taken, "a claimed run is a redelivery to the next worker");
        assertEquals(0, launcher.reviewLaunches);
    }
}
