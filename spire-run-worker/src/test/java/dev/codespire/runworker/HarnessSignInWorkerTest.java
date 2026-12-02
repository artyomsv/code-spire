package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.codespire.runworker.SignInWorkerFixture.SIGN_IN;
import static dev.codespire.runworker.SignInWorkerFixture.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sign-in handler acks on receipt and runs sign-ins on threads of its own; the worker reports as the unit's owner
 * only, names an owned start failure, and removes a unit it does not own on Cancel (design 2026-12-01, Part 2 §2,
 * §3a, §3g, §6a). The shutdown and the heartbeat have test classes of their own.
 */
class HarnessSignInWorkerTest {

    private final SignInWorkerFixture fixture = new SignInWorkerFixture();

    private final List<HarnessSignInResult> sent = fixture.sent;

    private final SignInWorkerFixture.FakeRuntime runtime = fixture.runtime;

    @AfterEach
    void releaseBlockedStarts() {
        fixture.releaseBlockedStarts();
    }

    /** The live failure: the handler held the record for the whole sign-in and the channel's threshold failed it. */
    @Test
    void handlerAcksBeforeTheSignInEnds() throws Exception {
        runtime.blockStarts();
        HarnessSignInWorker worker = fixture.worker();
        AtomicBoolean acked = new AtomicBoolean();
        Message<HarnessSignInCommand> message = Message.of(start(SIGN_IN), () -> {
            acked.set(true);
            return CompletableFuture.completedFuture(null);
        });

        CompletableFuture.runAsync(() -> worker.onCommand(message)).get(5, TimeUnit.SECONDS);

        assertTrue(acked.get(), "the record is acked while the sign-in still runs");
        assertTrue(runtime.entered.await(5, TimeUnit.SECONDS), "the sign-in runs on a thread of its own");
    }

    /** A record the deserializer could not read reaches the channel's dead-letter queue; an ack threw it away. */
    @Test
    void anUnreadableCommandIsNackedToTheDeadLetterQueue() {
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = task -> { throw new AssertionError("nothing to run for an unreadable record"); };
        AtomicBoolean acked = new AtomicBoolean();
        AtomicBoolean nacked = new AtomicBoolean();
        Message<HarnessSignInCommand> unreadable = Message.of((HarnessSignInCommand) null, () -> {
            acked.set(true);
            return CompletableFuture.completedFuture(null);
        }, failure -> {
            nacked.set(true);
            return CompletableFuture.completedFuture(null);
        });

        worker.onCommand(unreadable);

        assertTrue(nacked.get(), "nacked, so the dead-letter queue keeps it");
        assertFalse(acked.get(), "and not acked into nothing");
        assertEquals(List.of(), runtime.calls);
    }

    /** A Cancel queued behind the Starts it cancels was the outage run-control-in was split out to remove. */
    @Test
    void cancelDoesNotWaitBehindStarts() throws Exception {
        runtime.blockStarts();
        HarnessSignInWorker worker = fixture.worker();
        for (int i = 0; i < HarnessSignInWorker.START_PERMITS; i++) {
            worker.onCommand(Message.of(start(SIGN_IN + "-" + i)));
        }
        assertTrue(runtime.allEntered.await(5, TimeUnit.SECONDS), "every start permit is taken");

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel("TEST-cancelled", "TEST-reason")));

        assertTrue(fixture.awaitSent(HarnessSignInResult.Failed.class), "the cancel ran while every start was busy");
        HarnessSignInResult.Failed failed = (HarnessSignInResult.Failed) sent.getFirst();
        assertEquals("TEST-cancelled", failed.signInId());
        assertEquals(HarnessSignInResult.Failed.CANCELLED, failed.cause());
    }

    /**
     * A re-sent Start reaching a worker that does not own the unit must say nothing: a step from it would refresh a
     * dead owner's heartbeat and move the step back on screen (§3a).
     */
    @Test
    void nonOwnerEmitsNothing() {
        runtime.onStart = steps -> {
            throw new SignInRuntime.AlreadyClaimed(new SignInRuntime.Handle(SIGN_IN, "TEST-other-unit"), true);
        };
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of(), sent);
        assertEquals(Map.of(), worker.units.currentSteps());
    }

    /** The owner reports every step it reaches, the code, and the steps after it, in order. */
    @Test
    void ownerReportsEachStepAndTheCode() {
        runtime.onStart = steps -> {
            steps.accept(SignInStep.UNIT_CREATED);
            steps.accept(SignInStep.WAITING_FOR_CODE);
            return runtime.printCode();
        };
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of("Progress UNIT_CREATED", "Progress WAITING_FOR_CODE", "Prompted",
                "Progress WAITING_FOR_APPROVAL", "Progress COLLECTING", "Failed"), sent.stream()
                .map(SignInWorkerFixture::described).toList());
    }

    /**
     * The sign-in stays held while its unit is destroyed, so a duplicate Start loses the claim; once the session ends
     * nothing is held. A release before the destroy let the duplicate claim and then lost that claim to the next one.
     */
    @Test
    void theSignInStaysHeldUntilItsUnitIsDestroyed() {
        runtime.onStart = steps -> runtime.printCode();
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;
        List<Boolean> duplicateClaimed = new CopyOnWriteArrayList<>();
        runtime.onDestroy = () -> duplicateClaimed.add(worker.units.claim(SIGN_IN));

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of(false), duplicateClaimed, "a Start during the destroy finds the sign-in held");
        assertFalse(worker.units.holds(SIGN_IN), "the session released it when it ended");
    }

    /** Every runtime step is a wire step, in the wire's order, so a renamed or added step cannot be dropped unseen. */
    @Test
    void everyRuntimeStepIsAWireStepInOrder() {
        List<String> runtimeSteps = Arrays.stream(SignInStep.values()).map(SignInStep::name).toList();
        List<String> wireOrder = HarnessSignInResult.Progress.ORDER;

        assertTrue(wireOrder.containsAll(runtimeSteps), "unknown to the wire: " + runtimeSteps);
        List<String> wireSubsequence = wireOrder.stream().filter(runtimeSteps::contains).toList();
        assertEquals(runtimeSteps, wireSubsequence, "the runtime's steps are in the wire's order");
    }

    /** A unit this worker created and that failed is a fact about the sign-in, so it is named at once (§6a). */
    @Test
    void ownedStartFailureIsReportedByName() {
        runtime.onStart = steps -> {
            steps.accept(SignInStep.UNIT_CREATED);
            throw new SignInStartFailed(SignInStartFailed.IMAGE_UNAVAILABLE, "TEST-detail");
        };
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(start(SIGN_IN)));

        HarnessSignInResult.Failed failed = (HarnessSignInResult.Failed) sent.getLast();
        assertEquals(SignInStartFailed.IMAGE_UNAVAILABLE, failed.cause());
        assertEquals(OwnedStartFailure.sentence(SignInStartFailed.IMAGE_UNAVAILABLE), failed.detail());
    }

    /** On Docker a cancel only stops the container, and the removal was the owner's, who may be dead (§3g). */
    @Test
    void cancelOfForeignUnitDestroysIt() {
        runtime.found = Optional.of(new SignInRuntime.Handle(SIGN_IN, "TEST-foreign-unit"));
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel(SIGN_IN, "TEST-reason")));

        assertEquals(List.of("find", "cancel TEST-foreign-unit", "destroy TEST-foreign-unit"), runtime.calls);
        assertEquals(List.of(new HarnessSignInResult.Failed(SIGN_IN, HarnessSignInResult.Failed.CANCELLED,
                "TEST-reason")), sent);
    }
}
