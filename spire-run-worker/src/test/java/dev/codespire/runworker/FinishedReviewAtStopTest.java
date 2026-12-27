package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.runtime.RunHandle;
import jakarta.enterprise.inject.Vetoed;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A review whose agent has ended is paid for, so a worker that stops then reports its result, not worker_stopped. */
class FinishedReviewAtStopTest {

    private static final RunCommand.ExecuteReviewRun REVIEW = ReviewRunDispatcherTest.REVIEW;

    private static final RunHandle UNIT = new RunHandle(REVIEW.runId(), "TEST-unit");

    private static final Duration LONG = Duration.ofSeconds(30);

    private final List<RunResult> reportedByTheStop = new ArrayList<>();

    private final RunRegistry registry = new RunRegistry();

    /** What the broker had when the unit was stopped. */
    private final List<RunResult> sentBeforeTheCancel = new ArrayList<>();

    private final WatchdogFixture.ListingRuntime runtime = new WatchdogFixture.ListingRuntime() {
        @Override
        public void cancel(RunHandle handle) {
            sentBeforeTheCancel.addAll(results.sent);
            super.cancel(handle);
        }
    };

    private final RunDispatcherTest.FakeLeases leases = new RunDispatcherTest.FakeLeases(new ArrayList<>());

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(new ArrayList<>());

    private final RunDispatcherTest.FakeEmitter results = new RunDispatcherTest.FakeEmitter();

    private final ReadOnlyRunShutdown shutdown = shutdown();

    private ReadOnlyRunShutdown shutdown() {
        ReadOnlyRunShutdown bean = new ReadOnlyRunShutdown();
        bean.registry = registry;
        bean.runtime = runtime;
        bean.results = new WatchdogFixture.Reporter(reportedByTheStop);
        bean.leases = leases;
        bean.claims = claims;
        bean.deadline = new StopDeadline();
        bean.deadline.budget = Duration.ZERO;
        return bean;
    }

    /** Its agent ends, then something happens, then the launcher removes the unit as the real one does. */
    @Vetoed
    private final class EndedAgent extends RunLauncher {

        private final Runnable beforeTheTeardown;

        EndedAgent(Runnable beforeTheTeardown) {
            this.beforeTheTeardown = beforeTheTeardown;
        }

        @Override
        public RunResult launchReview(RunCommand.ExecuteReviewRun review, RunObserver observer) {
            observer.unitCreated(UNIT.providerRunId(), RunNotes.IGNORING);
            observer.agentEnded();
            beforeTheTeardown.run();
            // Qualified: the launcher has a field of the same name, which nothing sets here.
            new UnitRelease(FinishedReviewAtStopTest.this.runtime, review.runId()).destroy(UNIT, observer);
            return new RunReviewArtifact(review.runId(), review.review(), "TEST-findings", false, null, 1, List.of());
        }
    }

    private void reviewWith(Runnable beforeTheTeardown) {
        ReviewRunDispatcher lane = new ReviewRunDispatcher();
        lane.hand = new WorkInHand();
        lane.owed = DispatcherFixture.owedTo(lane.hand, results);
        lane.claims = claims;
        lane.runtime = runtime;
        lane.launcher = new EndedAgent(beforeTheTeardown);
        lane.results = results;
        lane.leases = leases;
        lane.registry = registry;
        lane.failures = RunLauncherTest.failuresWith(null);
        lane.resultAckSeconds = 1;
        RunCommand command = REVIEW;
        lane.onCommand(new RunDispatcherTest.Delivery(new ArrayList<>()).of(command)).toCompletableFuture().join();
    }

    @Test
    void theFinishedReviewIsTheOnlyResult() {
        reviewWith(() -> shutdown.stop(null));

        assertEquals(List.of(), reportedByTheStop);
        assertEquals("RunReviewArtifact", results.sent.getLast().getClass().getSimpleName());
    }

    @Test
    void itsKeptUnitIsStoppedBecauseItHoldsACredential() {
        reviewWith(() -> shutdown.stop(null));

        assertEquals(List.of(UNIT), runtime.cancelled);
        assertEquals("RunReviewArtifact", sentBeforeTheCancel.getLast().getClass().getSimpleName(),
                "a slow cluster must not hold the result back");
    }

    @Test
    void aKeptUnitThatCannotBeStoppedDoesNotCostTheResult() {
        runtime.cancelFails = new IllegalStateException("TEST-refused");

        reviewWith(() -> shutdown.stop(null));

        assertEquals("RunReviewArtifact", results.sent.getLast().getClass().getSimpleName());
    }

    @Test
    void itsUnitIsLeftForTheNextWorkerToRemoveInSilence() {
        reviewWith(() -> shutdown.stop(null));

        assertEquals(List.of(), runtime.destroyed, "the result must not wait for a teardown");
        assertTrue(leases.preserved);
        assertFalse(leases.released);
    }

    @Test
    void aResultTheBrokerRefusedLeavesTheLeaseToAge() {
        results.refuseAll = true;

        reviewWith(() -> shutdown.stop(null));

        assertFalse(leases.preserved, "the watchdog would remove the unit and never report the run");
        assertFalse(leases.released);
    }

    @Test
    void aWorkerThatDoesNotStopRemovesTheUnit() {
        reviewWith(() -> { });

        assertEquals(List.of(UNIT), runtime.destroyed);
        assertEquals(List.of(), runtime.cancelled);
        assertTrue(leases.released);
    }

    @Test
    void theStopWaitsUntilTheResultIsOut() throws InterruptedException {
        registry.begin(REVIEW.runId());
        registry.answer(REVIEW.runId());
        shutdown.deadline.budget = LONG;
        Thread stop = Thread.ofPlatform().start(() -> shutdown.stop(null));

        assertFalse(stop.join(Duration.ofMillis(300)), "the process would end under a finished review");
        registry.forget(REVIEW.runId());

        assertTrue(stop.join(LONG.dividedBy(2)), "the stop kept waiting after the run was over");
    }

    @Test
    void theStopDoesNotWaitForAReviewItAnsweredFor() throws InterruptedException {
        registry.begin(REVIEW.runId());
        shutdown.deadline.budget = LONG;
        Thread stop = Thread.ofPlatform().start(() -> shutdown.stop(null));

        assertTrue(stop.join(LONG.dividedBy(2)));
        assertEquals(1, reportedByTheStop.size());
    }
}
