package dev.codespire.runworker;

import static dev.codespire.runworker.SignInWorkerFixture.held;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.HarnessSignInResult;
import io.quarkus.runtime.ShutdownEvent;
import io.smallrye.reactive.messaging.kafka.Record;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.spi.ObserverMethod;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/** Stopped sign-ins are all reported before any wait, and the wait ends with the one deadline of the stop. */
class SignInStopWaitTest {

    private static final Duration SMALL = Duration.ofMillis(300);

    /** Far below the 30 s that each report would wait alone. */
    private static final Duration MARGIN = Duration.ofSeconds(10);

    private final SignInWorkerFixture fixture = new SignInWorkerFixture();

    private final CompletableFuture<Void> broker = new CompletableFuture<>();

    private final HarnessSignInWorker worker = worker();

    private HarnessSignInWorker worker() {
        HarnessSignInWorker made = fixture.worker();
        made.results = new Unanswered(fixture.sent, broker);
        made.ackSeconds = 30;
        held(made, "TEST-one");
        held(made, "TEST-two");
        return made;
    }

    private static Thread run(Runnable part) {
        return Thread.ofPlatform().daemon().start(part);
    }

    @Test
    void theStopSaysEverythingAndWaitsForNothing() throws InterruptedException {
        assertTrue(run(() -> worker.stop(null)).join(MARGIN), "the stop waited for the broker");
        assertEquals(2, fixture.sent.size());
    }

    @Test
    void aBrokerThatIsAwayHoldsTheStopForItsDeadlineOnly() throws InterruptedException {
        worker.deadline.budget = SMALL;
        worker.stop(null);

        assertTrue(run(() -> worker.awaitStopReports(null)).join(MARGIN), "each report waited on its own");
    }

    @Test
    void aSlowBrokerIsWaitedFor() throws InterruptedException {
        worker.deadline.budget = MARGIN.multipliedBy(6);
        worker.stop(null);
        Thread waiting = run(() -> worker.awaitStopReports(null));

        assertFalse(waiting.join(SMALL), "the reports were not waited for");
        broker.complete(null);
        assertTrue(waiting.join(MARGIN));
    }

    /** The reviews may have used all of it before. */
    @Test
    void nothingIsWaitedForWhenTheTimeOfTheStopIsOver() throws InterruptedException {
        AtomicLong now = new AtomicLong();
        worker.deadline.budget = MARGIN.multipliedBy(6);
        worker.deadline.nanoTime = now::get;
        worker.stop(null);
        now.set(worker.deadline.budget.toNanos());

        assertTrue(run(() -> worker.awaitStopReports(null)).join(MARGIN), "the reports got a time of their own");
        assertFalse(broker.isDone());
    }

    /** The calls to the runtime use the time of the stop too. */
    @Test
    void theClockStartsWithTheStopOfTheSignIns() {
        AtomicLong now = new AtomicLong();
        worker.deadline.budget = Duration.ofSeconds(45);
        worker.deadline.nanoTime = now::get;

        worker.stop(null);
        now.set(Duration.ofSeconds(1).toNanos());

        assertEquals(Duration.ofSeconds(44), worker.deadline.timeLeft());
    }

    /** {@link ReadOnlyRunShutdown} has the default priority, and it must not wait behind a silent broker to stop a unit. */
    @Test
    void theReadOnlyRunsEndBetweenTheReportsAndTheWait() throws NoSuchMethodException {
        assertTrue(priorityOf("stop") < ObserverMethod.DEFAULT_PRIORITY);
        assertTrue(priorityOf("awaitStopReports") > ObserverMethod.DEFAULT_PRIORITY);
    }

    private static int priorityOf(String observer) throws NoSuchMethodException {
        return HarnessSignInWorker.class.getDeclaredMethod(observer, ShutdownEvent.class).getParameters()[0]
                .getAnnotation(Priority.class).value();
    }

    /** A broker that takes a record and says nothing until the test does. */
    private record Unanswered(List<HarnessSignInResult> sent, CompletableFuture<Void> broker)
            implements Emitter<Record<String, HarnessSignInResult>> {
        @Override
        public CompletionStage<Void> send(Record<String, HarnessSignInResult> record) {
            sent.add(record.value());
            return broker;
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
