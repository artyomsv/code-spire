package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import io.smallrye.reactive.messaging.kafka.Record;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sign-in handler acks on receipt and runs sign-ins on threads of its own; the worker reports as the unit's owner
 * only, names an owned start failure, removes a unit it does not own on Cancel, and stops its units on shutdown
 * (design 2026-12-01, Part 2 §2, §3a, §3g, §6a).
 */
class HarnessSignInWorkerTest {

    private static final String SIGN_IN = "TEST-sign-in";

    private final List<HarnessSignInResult> sent = new CopyOnWriteArrayList<>();

    private final FakeRuntime runtime = new FakeRuntime();

    @AfterEach
    void releaseBlockedStarts() {
        runtime.release.countDown();
    }

    private HarnessSignInWorker worker() {
        HarnessSignInWorker worker = new HarnessSignInWorker();
        worker.runtime = runtime;
        worker.harnesses = new HarnessRegistry();
        worker.ackSeconds = 5;
        worker.results = new Capturing(sent, id -> false);
        return worker;
    }

    private static HarnessSignInCommand.Start start(String signInId) {
        return new HarnessSignInCommand.Start(signInId, "codex", "TEST-image", 840, Instant.now(), 240);
    }

    /** The live failure: the handler held the record for the whole sign-in and the channel's threshold failed it. */
    @Test
    void handlerAcksBeforeTheSignInEnds() throws Exception {
        runtime.blockStarts();
        HarnessSignInWorker worker = worker();
        AtomicBoolean acked = new AtomicBoolean();
        Message<HarnessSignInCommand> message = Message.of(start(SIGN_IN), () -> {
            acked.set(true);
            return CompletableFuture.completedFuture(null);
        });

        CompletableFuture.runAsync(() -> worker.onCommand(message)).get(5, TimeUnit.SECONDS);

        assertTrue(acked.get(), "the record is acked while the sign-in still runs");
        assertTrue(runtime.entered.await(5, TimeUnit.SECONDS), "the sign-in runs on a thread of its own");
    }

    /** A Cancel queued behind the Starts it cancels was the outage run-control-in was split out to remove. */
    @Test
    void cancelDoesNotWaitBehindStarts() throws Exception {
        runtime.blockStarts();
        HarnessSignInWorker worker = worker();
        for (int i = 0; i < HarnessSignInWorker.START_PERMITS; i++) {
            worker.onCommand(Message.of(start(SIGN_IN + "-" + i)));
        }
        assertTrue(runtime.allEntered.await(5, TimeUnit.SECONDS), "every start permit is taken");

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel("TEST-cancelled", "TEST-reason")));

        assertTrue(awaitSent(HarnessSignInResult.Failed.class), "the cancel ran while every start was busy");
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
        HarnessSignInWorker worker = worker();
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
        HarnessSignInWorker worker = worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of("Progress UNIT_CREATED", "Progress WAITING_FOR_CODE", "Prompted",
                "Progress WAITING_FOR_APPROVAL", "Progress COLLECTING", "Failed"), sent.stream()
                .map(HarnessSignInWorkerTest::described).toList());
    }

    /**
     * The sign-in stays held while its unit is destroyed, so a duplicate Start loses the claim; once the session ends
     * nothing is held. A release before the destroy let the duplicate claim and then lost that claim to the next one.
     */
    @Test
    void theSignInStaysHeldUntilItsUnitIsDestroyed() {
        runtime.onStart = steps -> runtime.printCode();
        HarnessSignInWorker worker = worker();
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
        List<String> runtimeSteps = java.util.Arrays.stream(SignInStep.values()).map(SignInStep::name).toList();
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
        HarnessSignInWorker worker = worker();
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
        HarnessSignInWorker worker = worker();
        worker.threads = Runnable::run;

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel(SIGN_IN, "TEST-reason")));

        assertEquals(List.of("find", "cancel TEST-foreign-unit", "destroy TEST-foreign-unit"), runtime.calls);
        assertEquals(List.of(new HarnessSignInResult.Failed(SIGN_IN, HarnessSignInResult.Failed.CANCELLED,
                "TEST-reason")), sent);
    }

    /** SIGTERM: every owned unit is cancelled and reported at once; no unit is waited on, no Start is taken. */
    @Test
    void shutdownCancelsOwnedUnitsAndReportsWorkerStopped() {
        HarnessSignInWorker worker = worker();
        worker.threads = Runnable::run;
        worker.units.claim(SIGN_IN);
        worker.units.own(SIGN_IN, new SignInRuntime.Handle(SIGN_IN, "TEST-owned-unit"));

        worker.stop(null);
        worker.onCommand(Message.of(start("TEST-after-stop")));

        assertEquals(List.of("cancel TEST-owned-unit"), runtime.calls);
        assertEquals(List.of(new HarnessSignInResult.Failed(SIGN_IN, HarnessSignInResult.Failed.WORKER_STOPPED,
                SignInSession.STOPPED_DETAIL)), sent);
    }

    /** Whether the emitter still delivers on shutdown is not proven, so a failed send must not stop the next unit. */
    @Test
    void aFailedShutdownSendStillStopsTheNextUnit() {
        HarnessSignInWorker worker = worker();
        worker.results = new Capturing(sent, id -> true);
        for (String id : List.of("TEST-one", "TEST-two")) {
            worker.units.claim(id);
            worker.units.own(id, new SignInRuntime.Handle(id, id + "-unit"));
        }

        worker.stop(null);

        assertEquals(List.of("cancel TEST-one-unit", "cancel TEST-two-unit"), runtime.calls.stream().sorted().toList());
    }

    /** At startup the emitter is not yet usable, and the sweep's report failed there (§6c). */
    @Test
    void theSweepWaitsPastStartup() throws NoSuchMethodException {
        io.quarkus.scheduler.Scheduled scheduled = HarnessSignInWorker.class.getDeclaredMethod("destroyAbandonedUnits")
                .getAnnotation(io.quarkus.scheduler.Scheduled.class);

        assertEquals("${spire.harness-sign-in.sweep-delay:2m}", scheduled.delayed());
    }

    /**
     * Every held sign-in with a step is repeated, a claim still inside the runtime's start included; one with no step
     * yet, or one this process does not hold, is not (§3a).
     */
    @Test
    void heartbeatRepeatsOwnedStepsOnly() {
        HarnessSignInWorker worker = worker();
        worker.clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        worker.units.claim("TEST-starting");
        worker.units.reached("TEST-starting", HarnessSignInResult.Progress.SEAL_RUNNING);
        held(worker, "TEST-prompted");
        worker.units.reached("TEST-prompted", HarnessSignInResult.Progress.WAITING_FOR_APPROVAL);
        held(worker, "TEST-no-step");
        worker.units.reached("TEST-not-held", HarnessSignInResult.Progress.UNIT_CREATED);

        worker.heartbeat();

        assertEquals(Set.of(
                new HarnessSignInResult.Progress("TEST-starting", HarnessSignInResult.Progress.SEAL_RUNNING, Instant.EPOCH),
                new HarnessSignInResult.Progress("TEST-prompted", HarnessSignInResult.Progress.WAITING_FOR_APPROVAL,
                        Instant.EPOCH)), Set.copyOf(sent));
        assertEquals(2, sent.size());
    }

    /** A unit that ended, or a worker that is stopping, beats no more: a beat would keep a dead row open. */
    @Test
    void heartbeatStopsWhenTheUnitEnds() {
        HarnessSignInWorker worker = worker();
        held(worker, SIGN_IN);
        worker.units.reached(SIGN_IN, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        worker.heartbeat();
        assertEquals(1, sent.size());

        worker.units.release(SIGN_IN);
        worker.heartbeat();
        assertEquals(1, sent.size(), "the unit ended");

        held(worker, "TEST-other");
        worker.units.reached("TEST-other", HarnessSignInResult.Progress.WAITING_FOR_CODE);
        worker.units.stopAll();
        worker.heartbeat();
        assertEquals(1, sent.size(), "the worker is stopping");
    }

    /**
     * One failed send must not end the pass. Each sign-in fails in turn, so the other must be sent whichever order the
     * pass takes.
     */
    @Test
    void aFailedBeatStillReachesTheNextSignIn() {
        HarnessSignInWorker worker = worker();
        java.util.concurrent.atomic.AtomicReference<String> failing = new java.util.concurrent.atomic.AtomicReference<>();
        worker.results = new Capturing(sent, id -> id.equals(failing.get()));
        for (String id : List.of("TEST-one", "TEST-two")) {
            held(worker, id);
            worker.units.reached(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        }

        failing.set("TEST-one");
        worker.heartbeat();
        failing.set("TEST-two");
        worker.heartbeat();

        assertEquals(List.of("TEST-two", "TEST-one"), sent.stream().map(HarnessSignInResult::signInId).toList());
    }

    /** The shutdown's pass cannot see a unit still being created; the start stops it once it owns it. */
    @Test
    void aStartThatEndsAfterShutdownBeganStopsItsUnit() {
        HarnessSignInWorker worker = worker();
        worker.threads = Runnable::run;
        runtime.onStart = steps -> {
            worker.stop(null);
            return runtime.printCode();
        };

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of("cancel TEST-unit"), runtime.calls);
        assertEquals(List.of(new HarnessSignInResult.Failed(SIGN_IN, HarnessSignInResult.Failed.WORKER_STOPPED,
                SignInSession.STOPPED_DETAIL)), sent);
    }

    /** After worker_stopped, a failure of a task must not send a second terminal result. */
    @Test
    void aFailureWhileStoppingSendsNothing() {
        HarnessSignInWorker worker = worker();
        worker.threads = Runnable::run;
        runtime.findFailure = new IllegalStateException("TEST cluster unreachable");
        worker.stop(null);

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel(SIGN_IN, "TEST-reason")));

        assertEquals(List.of("find"), runtime.calls);
        assertEquals(List.of(), sent);
    }

    private static void held(HarnessSignInWorker worker, String signInId) {
        worker.units.claim(signInId);
        worker.units.own(signInId, new SignInRuntime.Handle(signInId, signInId + "-unit"));
    }

    private boolean awaitSent(Class<?> type) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < until) {
            if (sent.stream().anyMatch(type::isInstance)) return true;
            Thread.sleep(20);
        }
        return false;
    }

    private static String described(HarnessSignInResult result) {
        return result instanceof HarnessSignInResult.Progress progress
                ? "Progress " + progress.step() : result.getClass().getSimpleName();
    }

    /** Every method a sign-in, a cancel, the shutdown or the sweep reaches, so none falls through unnoticed. */
    private static final class FakeRuntime implements SignInRuntime {

        final List<String> calls = new CopyOnWriteArrayList<>();
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch allEntered = new CountDownLatch(HarnessSignInWorker.START_PERMITS);
        java.util.function.Function<Consumer<SignInStep>, Handle> onStart =
                steps -> { throw new AssertionError("no start expected"); };
        Optional<Handle> found = Optional.empty();
        RuntimeException findFailure;
        Runnable onDestroy = () -> { };
        private Consumer<String> lines;

        void blockStarts() {
            onStart = steps -> {
                entered.countDown();
                allEntered.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("TEST released");
            };
        }

        Handle printCode() {
            lines.accept("   https://auth.openai.com/codex/device");
            lines.accept("   ABCD-12345");
            return new Handle(SIGN_IN, "TEST-unit");
        }

        @Override public RuntimeType type() { return RuntimeType.DOCKER; }

        @Override
        public Handle start(SignInUnitSpec spec, Consumer<String> output, Consumer<SignInStep> steps) {
            this.lines = output;
            return onStart.apply(steps);
        }

        @Override public Exit awaitExit(Handle handle, Duration within) { return new Exit.Observed(1); }

        @Override public Optional<byte[]> result(Handle handle, String resultPath) { return Optional.empty(); }

        @Override public void cancel(Handle handle) { calls.add("cancel " + handle.reference()); }

        @Override
        public boolean destroy(Handle handle) {
            calls.add("destroy " + handle.reference());
            onDestroy.run();
            return true;
        }

        @Override
        public Optional<Handle> find(String unitId) {
            calls.add("find");
            if (findFailure != null) throw findFailure;
            return found;
        }

        @Override
        public List<Handle> discover(Duration olderThan) {
            throw new AssertionError("discover is age-fenced; a cancel must use find (§2f)");
        }
    }

    private record Capturing(List<HarnessSignInResult> sent, java.util.function.Predicate<String> failsFor)
            implements Emitter<Record<String, HarnessSignInResult>> {
        @Override
        public CompletionStage<Void> send(Record<String, HarnessSignInResult> record) {
            if (failsFor.test(record.key())) throw new IllegalStateException("TEST emitter closed");
            sent.add(record.value());
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public <M extends Message<? extends Record<String, HarnessSignInResult>>> void send(M message) {
            throw new UnsupportedOperationException("the worker sends records, not messages");
        }

        @Override public void complete() { }

        @Override public void error(Exception e) { }

        @Override public boolean isCancelled() { return false; }

        @Override public boolean hasRequests() { return true; }
    }
}
