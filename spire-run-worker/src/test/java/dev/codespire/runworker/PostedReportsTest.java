package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import io.smallrye.reactive.messaging.kafka.Record;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A run waits for the broker only with its result: {@link LongestWork} counts no other wait. */
class PostedReportsTest {

    private static final String RUN = RunDispatcherTest.EXECUTE.runId();

    /** Far below {@link #ACK_SECONDS}. */
    private static final Duration MARGIN = Duration.ofSeconds(20);

    private static final long ACK_SECONDS = 300;

    private static final RunCredentialObserved OBSERVED = new RunCredentialObserved(RUN, Instant.EPOCH, Map.of());

    private final List<RunResult> asked = Collections.synchronizedList(new ArrayList<>());

    /** It answers for a result, and never for anything before it. */
    private final RunDispatcherTest.FakeEmitter broker = new RunDispatcherTest.FakeEmitter() {
        @Override
        public CompletionStage<Void> send(Record<String, RunResult> record) {
            asked.add(record.value());
            return record.value() instanceof RunResult.RunFinished ? CompletableFuture.completedFuture(null)
                    : new CompletableFuture<>();
        }
    };

    @AfterEach
    void secrets() {
        LiveSecrets.forget(RUN);
    }

    private static void endsSoon(Runnable part) throws InterruptedException {
        assertTrue(Thread.ofPlatform().daemon().start(part).join(MARGIN), "it waited for the broker");
    }

    @Test
    void theStartOfARunHoldsNothingUp() throws InterruptedException {
        DispatcherFixture fixture = new DispatcherFixture();
        fixture.dispatcher.results = broker;
        fixture.dispatcher.resultAckSeconds = ACK_SECONDS;

        endsSoon(() -> fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order)
                .of(RunDispatcherTest.EXECUTE)).toCompletableFuture().join());

        assertEquals(List.of("RunStarted", "RunFinished"),
                asked.stream().map(result -> result.getClass().getSimpleName()).toList());
    }

    @Test
    void theLimitNumbersOfARunHoldNothingUp() throws InterruptedException {
        RunLeaseKeeper keeper = new RunLeaseKeeper(null, new LaneResults(broker, ACK_SECONDS), RunDispatcherTest.EXECUTE);

        endsSoon(() -> keeper.credentialObserved(OBSERVED));

        assertEquals(List.of(OBSERVED), asked);
    }

    /** The real reporter, on the broker that does not answer. */
    private WorkRunWorker buildWorker() {
        WorkRunWorker worker = new WorkRunWorker();
        worker.results = new RunResultReporter();
        worker.results.results = broker;
        worker.results.ackSeconds = ACK_SECONDS;
        return worker;
    }

    @Test
    void theStartOfAHeldBuildHoldsNothingUp() throws InterruptedException {
        WorkRunWorker worker = buildWorker();
        worker.registry = new RunRegistry();
        worker.leases = new RunDispatcherTest.FakeLeases(new ArrayList<>());
        worker.claims = new RunDispatcherTest.FakeClaims(new ArrayList<>());
        worker.store = new WorkRunStore() {
            @Override
            public void recordUnit(String runId, String unitId) { }

            @Override
            public boolean revoked(RunCommand.ExecuteWorkRun command) {
                return false;
            }
        };

        endsSoon(() -> new HeldBuildObserver(worker, HeldRunLauncherTest.COMMAND).unitCreated("TEST-unit", RunNotes.IGNORING));

        assertEquals(List.of("RunStarted"), asked.stream().map(result -> result.getClass().getSimpleName()).toList());
    }

    @Test
    void theLimitNumbersOfAHeldBuildHoldNothingUp() throws InterruptedException {
        WorkRunWorker worker = buildWorker();

        endsSoon(() -> new HeldBuildObserver(worker, null).credentialObserved(OBSERVED));

        assertEquals(List.of(OBSERVED), asked);
    }
}
