package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.runtime.RunHandle;
import jakarta.enterprise.inject.Vetoed;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A worker that stops ends its open read-only runs and answers for each of them once. */
class ReadOnlyRunShutdownTest {

    private static final String RUN_A = "TEST-run-a";

    private static final String RUN_B = "TEST-run-b";

    private static final String REVIEW_RUN = ReviewRunDispatcherTest.REVIEW.runId();

    private static final String REAPED = "/" + OrphanWatchdog.REAP_SLOT;

    private final List<String> order = new ArrayList<>();

    private final List<RunResult> reported = new ArrayList<>();

    private final RunRegistry registry = new RunRegistry();

    private final WatchdogFixture.ListingRuntime runtime = new WatchdogFixture.ListingRuntime();

    private final WatchdogFixture.Reporter reporter = new WatchdogFixture.Reporter(reported);

    private final RunDispatcherTest.FakeLeases leases = new RunDispatcherTest.FakeLeases(order);

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(order);

    private final ReadOnlyRunShutdown shutdown = shutdown();

    private ReadOnlyRunShutdown shutdown() {
        ReadOnlyRunShutdown bean = new ReadOnlyRunShutdown();
        bean.registry = registry;
        bean.runtime = runtime;
        bean.results = reporter;
        bean.leases = leases;
        bean.claims = claims;
        bean.budget = Duration.ZERO;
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
        assertTrue(failed.detail().contains("this run"), "a specification is not a review: " + failed.detail());
    }

    /** Without it the page of a fix that was cut says that nobody knows, and a person must look at the branch first. */
    @Test
    void theReportOfAStoppedRunSaysThatNothingWasPushed() {
        running(RUN_A);

        shutdown.stop(null);

        assertEquals(Boolean.FALSE, ((RunResult.RunFailed) reported.getFirst()).facts().pushed());
    }

    /** The stop's report is charged, and the run's own start may never have arrived. */
    @Test
    void theReportOfAStoppedRunNamesWhoPays() {
        HarnessPayer payer = new HarnessPayer("TEST-member-id", 3);
        registry.begin(RUN_A, payer);

        shutdown.stop(null);

        assertEquals(payer, reported.getFirst().payer());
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
    void aCancelledRunIsLeftToSayItWasCancelled() {
        running(RUN_A);
        registry.cancel(RUN_A);

        shutdown.stop(null);

        assertEquals(List.of(), reported, "WORKER_FAILED would restart a review that was stopped on purpose");
        assertTrue(registry.answer(RUN_A));
    }

    /** Only its claim says so: the cancel found no registered unit. */
    @Test
    void aRunCancelledWhileItsUnitIsCreatedIsLeftToSayItWasCancelled() {
        registry.begin(RUN_A);
        claims.claim(RUN_A, RunDispatcher.CANCEL_SLOT);

        shutdown.stop(null);

        assertEquals(List.of(), reported);
        assertTrue(registry.answer(RUN_A));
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

    /** What the launcher of a begun review asks, as the lane builds it. */
    private RunObserver observerOfTheReview() {
        registry.begin(REVIEW_RUN);
        RunLane lane = new RunLane(claims, runtime, leases, registry, RunLauncherTest.failuresWith(null), results, null, 1);
        return new RunLeaseKeeper(lane, new LaneResults(results, 1), ReviewRunDispatcherTest.REVIEW.execution());
    }

    /** A review whose worker stops while it runs, and whose unit the launcher then leaves in place. */
    @Vetoed
    private static final class StoppedWhileRunning extends RunLauncher {

        private final Runnable stop;

        StoppedWhileRunning(Runnable stop) {
            this.stop = stop;
        }

        @Override
        public RunResult launchReview(RunCommand.ExecuteReviewRun review, RunObserver observer) {
            observer.unitCreated("TEST-unit", RunNotes.IGNORING);
            stop.run();
            return new RunResult.RunFailed(review.runId(), RunFailureCause.SANDBOX_LOST.name(), "TEST-unit-gone", true,
                    null, List.of());
        }
    }

    private RunDispatcherTest.Delivery deliverReview() {
        return deliverReviewTo(launcher);
    }

    private RunDispatcherTest.Delivery deliverReviewTo(RunLauncher launcher) {
        ReviewRunDispatcher lane = new ReviewRunDispatcher();
        lane.hand = new WorkInHand();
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
    void aStopTheBrokerDidNotHearOfIsReportedOnceByTheWatchdog() {
        reporter.publishes = false;

        deliverReviewTo(new StoppedWhileRunning(() -> shutdown.stop(null)));

        assertFalse(leases.preserved, "the watchdog would remove the unit in silence");
        assertFalse(leases.released);
        runtime.units.add(unitOf(REVIEW_RUN));
        WatchdogFixture nextWorker = new WatchdogFixture(runtime, claims);
        nextWorker.leases.abandoned(REVIEW_RUN);
        nextWorker.sweep();
        nextWorker.sweep();
        assertEquals(1, nextWorker.reported.size());
    }

    @Test
    void theRunsOwnThreadKeepsAUnitThatTheStopAnsweredFor() {
        RunObserver observer = observerOfTheReview();
        UnitRelease release = new UnitRelease(runtime, REVIEW_RUN);

        shutdown.stop(null);
        release.destroy(unitOf(REVIEW_RUN), observer);

        assertEquals(List.of(), runtime.destroyed, "nothing is left to name a run whose report was lost");
    }

    @Test
    void noUnitStartsAfterTheStopAnswered() {
        RunObserver observer = observerOfTheReview();
        observer.beforeUnit();

        shutdown.stop(null);

        assertThrows(IllegalStateException.class, observer::beforeUnit);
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
