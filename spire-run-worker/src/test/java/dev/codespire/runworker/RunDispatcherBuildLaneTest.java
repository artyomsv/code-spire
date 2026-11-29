package dev.codespire.runworker;

import static dev.codespire.runworker.RunDispatcherTest.EXECUTE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** M5: the build lane on an arm that serves review runs only, and a create a cancel stopped (DispatcherFixture). */
class RunDispatcherBuildLaneTest {

    private final DispatcherFixture fixture = new DispatcherFixture();

    /**
     * A runtime that serves review runs only refuses a build before any lease or unit, as BAD_COMMAND with its own
     * detail. The claim is still written, so a redelivery of the same command runs nothing either.
     */
    @Test
    void aBuildLaneCommandOnAnArmThatRefusesItFailsBadCommandBeforeAnyUnit() {
        fixture.runtime.buildLaneRefusal = Optional.of("TEST-refusal");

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
