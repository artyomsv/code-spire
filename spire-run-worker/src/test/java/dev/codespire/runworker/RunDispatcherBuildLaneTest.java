package dev.codespire.runworker;

import static dev.codespire.runworker.DraftDispatchTest.DRAFT;
import static dev.codespire.runworker.RunDispatcherTest.EXECUTE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.runtime.LaneWork;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** M5: the build lane on an arm that cannot run all of its work, and a create a cancel stopped (DispatcherFixture). */
class RunDispatcherBuildLaneTest {

    private final DispatcherFixture fixture = new DispatcherFixture();

    /**
     * A runtime that cannot build refuses a pushing run before any lease or unit, as BAD_COMMAND with its own
     * detail. The claim is still written, so a redelivery of the same command runs nothing either.
     */
    @Test
    void aBuildLaneCommandOnAnArmThatRefusesItFailsBadCommandBeforeAnyUnit() {
        fixture.runtime.refusals.put(LaneWork.PUSHING_RUN, "TEST-refusal");

        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(fixture.order);
        fixture.dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertTrue(delivery.acked);
        assertEquals(List.of("claim", "ack"), fixture.order, "no cancel read, no lease, no launch");
        assertEquals(0, fixture.launcher.launches);
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, fixture.results.sent.getFirst());
        assertEquals(1, fixture.results.sent.size());
        assertEquals("BAD_COMMAND", failed.cause());
        assertEquals("TEST-refusal", failed.detail());
        assertFalse(failed.retryable());
        assertTrue(fixture.claims.taken.contains(EXECUTE.runId() + "/" + RunDispatcher.EXECUTE_SLOT));

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(EXECUTE)).toCompletableFuture()
                .join();
        assertEquals(1, fixture.results.sent.size(), "a redelivery is dropped by the claim");
        assertEquals(0, fixture.launcher.launches);
    }

    /** The refusal is per kind of work: an arm that cannot build still runs a specification or a plan. */
    @Test
    void aDraftRunsOnAnArmThatRefusesOnlyBuilds() {
        fixture.runtime.refusals.put(LaneWork.PUSHING_RUN, "TEST-refusal");
        fixture.runtime.refusals.put(LaneWork.HELD_BUILD, "TEST-refusal");

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(DRAFT)).toCompletableFuture()
                .join();

        assertEquals(1, fixture.launcher.readOnlyLaunches);
        assertInstanceOf(RunWorkArtifact.class, fixture.results.sent.getLast());
    }

    @Test
    void aRefusedDraftTakesNoLeaseAndLaunchesNothing() {
        fixture.runtime.refusals.put(LaneWork.DRAFT, "TEST-draft-refusal");

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(DRAFT)).toCompletableFuture()
                .join();

        assertEquals(List.of("claim", "ack"), fixture.order, "no cancel read, no lease, no launch");
        assertEquals(0, fixture.launcher.readOnlyLaunches);
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, fixture.results.sent.getFirst());
        assertEquals("BAD_COMMAND", failed.cause());
        assertEquals("TEST-draft-refusal", failed.detail());
    }

    /** A stopping worker answers for the runs it finds here; a build is not one, because its checkpoint may be held. */
    @Test
    void aRunningDraftIsOpenForTheStoppingWorkerAndABuildIsNot() {
        List<Set<String>> open = new ArrayList<>();
        fixture.launcher.onLaunch = () -> open.add(fixture.registry.unanswered());

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(DRAFT)).toCompletableFuture()
                .join();
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(EXECUTE)).toCompletableFuture()
                .join();

        assertEquals(List.of(Set.of(DRAFT.runId()), Set.of()), open);
        assertEquals(Set.of(), fixture.registry.unanswered(), "a finished draft is forgotten");
    }

    /** Nobody would publish its work after this worker, so the stop ends it and says so. */
    @Test
    void aPushingRunIsOpenForTheStoppingWorkerOnAnArmThatPublishesLate() {
        List<Set<String>> open = new ArrayList<>();
        fixture.runtime.publishWindow = java.time.Duration.ofSeconds(1);
        fixture.launcher.onLaunch = () -> open.add(fixture.registry.unanswered());

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(EXECUTE)).toCompletableFuture()
                .join();

        assertEquals(List.of(Set.of(EXECUTE.runId())), open);
    }

    /** The cancel took the publisher's log with it, and the operator must look for a branch. */
    @Test
    void aCancelDuringThePublicationStillSaysThatThePushIsUnknown() {
        fixture.launcher.result = new RunResult.RunFailed(EXECUTE.runId(), RunFailureCause.SALVAGE_FAILED.name(),
                "TEST-not known whether it was pushed", false, null, List.of());
        fixture.launcher.onLaunch = () -> fixture.registry.cancel(EXECUTE.runId());

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(EXECUTE)).toCompletableFuture()
                .join();

        RunResult.RunFailed reported = (RunResult.RunFailed) fixture.results.sent.getLast();
        assertEquals(RunFailureCause.CANCELLED, RunFailureCause.of(reported.cause()));
        assertTrue(reported.detail().contains("TEST-not known whether it was pushed"), reported.detail());
    }

    /**
     * A cancel that stopped a unit while {@code create} still ran (the Kubernetes arm reads its cancel mark between
     * steps) makes the create fail, so no unit is announced and the registry never hears of the cancel. Only the claim
     * says why; without reading it the run is RUNTIME_UNAVAILABLE, which is retried.
     */
    @Test
    void aCreateStoppedByACancelIsReportedCancelledNotRetried() {
        fixture.claims.appearAfterFirstRead = EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT;
        fixture.launcher.unitId = null;
        fixture.launcher.result = new RunResult.RunFailed(EXECUTE.runId(), RunFailureCause.RUNTIME_UNAVAILABLE.name(),
                "the run was cancelled before its unit pod was created", true, null, List.of());

        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(EXECUTE)).toCompletableFuture()
                .join();

        RunResult.RunFailed reported = (RunResult.RunFailed) fixture.results.sent.getLast();
        assertEquals(RunFailureCause.CANCELLED, RunFailureCause.of(reported.cause()));
        assertFalse(reported.retryable(), "a run somebody stopped must not be retried on its own");
    }
}
