package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import io.smallrye.reactive.messaging.kafka.Record;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** A sign-in worker on a fake runtime and a capturing emitter, shared by the worker's test classes. */
final class SignInWorkerFixture {

    static final String SIGN_IN = "TEST-sign-in";

    final List<HarnessSignInResult> sent = new CopyOnWriteArrayList<>();

    final FakeRuntime runtime = new FakeRuntime();

    HarnessSignInWorker worker() {
        HarnessSignInWorker worker = new HarnessSignInWorker();
        worker.hand = new WorkInHand();
        worker.runtime = runtime;
        worker.harnesses = new HarnessRegistry();
        worker.deadline = new StopDeadline();
        worker.deadline.budget = Duration.ofSeconds(5);
        worker.ackSeconds = 5;
        worker.results = new Capturing(sent, id -> false);
        return worker;
    }

    /** Lets a start blocked in the fake runtime finish, so no thread outlives its test. */
    void releaseBlockedStarts() {
        runtime.release.countDown();
    }

    static HarnessSignInCommand.Start start(String signInId) {
        return new HarnessSignInCommand.Start(signInId, "codex", "TEST-image", 840, Instant.now(), 240);
    }

    /** A sign-in this process claimed and owns a unit for. */
    static void held(HarnessSignInWorker worker, String signInId) {
        worker.units.claim(signInId);
        worker.units.own(signInId, new SignInRuntime.Handle(signInId, signInId + "-unit"));
    }

    boolean awaitSent(Class<?> type) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < until) {
            if (sent.stream().anyMatch(type::isInstance)) return true;
            Thread.sleep(20);
        }
        return false;
    }

    static String described(HarnessSignInResult result) {
        return result instanceof HarnessSignInResult.Progress progress
                ? "Progress " + progress.step() : result.getClass().getSimpleName();
    }

    /** Every method a sign-in, a cancel, the shutdown or the sweep reaches, so none falls through unnoticed. */
    static final class FakeRuntime implements SignInRuntime {

        final List<String> calls = new CopyOnWriteArrayList<>();
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch allEntered = new CountDownLatch(HarnessSignInWorker.START_PERMITS);
        Function<Consumer<SignInStep>, Handle> onStart = steps -> { throw new AssertionError("no start expected"); };
        Optional<Handle> found = Optional.empty();
        /** What the last start was asked to make. */
        SignInUnitSpec started;
        RuntimeException findFailure;
        RuntimeException removeFailure;
        Runnable onDestroy = () -> { };
        Duration endWindow = Duration.ZERO;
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

        @Override public Duration endWindow() { return endWindow; }

        @Override
        public Handle start(SignInUnitSpec spec, Consumer<String> output, Consumer<SignInStep> steps) {
            this.lines = output;
            this.started = spec;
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
        public void removeNow(Handle handle) {
            calls.add("remove " + handle.reference());
            if (removeFailure != null) throw removeFailure;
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

    record Capturing(List<HarnessSignInResult> sent, Predicate<String> failsFor)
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
