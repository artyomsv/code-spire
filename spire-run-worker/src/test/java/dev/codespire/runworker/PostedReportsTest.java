package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/**
 * A run waits for the broker with its limit numbers and with its result, and with nothing else: {@link LongestWork} counts
 * no other wait.
 */
class PostedReportsTest {

    private static final String RUN = RunDispatcherTest.EXECUTE.runId();

    /** Far below {@link #ACK_SECONDS}. */
    private static final Duration MARGIN = Duration.ofSeconds(20);

    private static final long ACK_SECONDS = 300;

    private static final RunCredentialObserved OBSERVED = new RunCredentialObserved(RUN, Instant.EPOCH, Map.of());

    private static final RunResult FAILED = HeldBuildUsers.inUse(RUN);

    private final List<RunResult> asked = Collections.synchronizedList(new ArrayList<>());

    /** The broker's answer to the limit numbers of a run. */
    private final CompletableFuture<Void> takesTheNumbers = new CompletableFuture<>();

    /** It answers for a result, for the limit numbers when the test says so, and never for anything else. */
    private final RunDispatcherTest.FakeEmitter broker = new RunDispatcherTest.FakeEmitter() {
        @Override
        public CompletionStage<Void> send(Record<String, RunResult> record) {
            asked.add(record.value());
            return switch (record.value()) {
                case RunResult.RunFinished finished -> CompletableFuture.completedFuture(null);
                case RunResult.RunFailed failed -> CompletableFuture.completedFuture(null);
                case RunCredentialObserved numbers -> takesTheNumbers;
                default -> new CompletableFuture<>();
            };
        }
    };

    @AfterEach
    void secrets() {
        LiveSecrets.forget(RUN);
    }

    private static void endsSoon(Runnable part) throws InterruptedException {
        assertTrue(Thread.ofPlatform().daemon().start(part).join(MARGIN), "it waited for the broker");
    }

    /** @param part sends the limit numbers, and then {@link #FAILED} */
    private void failsOnlyAfterTheNumbers(Runnable part) throws InterruptedException {
        Thread run = Thread.ofPlatform().daemon().start(part);

        assertFalse(run.join(Duration.ofSeconds(1)), "it did not wait for the broker");
        assertEquals(List.of(OBSERVED), asked);

        takesTheNumbers.complete(null);
        assertTrue(run.join(MARGIN), "it still waits for the broker");
        assertEquals(List.of(OBSERVED, FAILED), asked);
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
    void theFailureOfARunWaitsForItsLimitNumbers() throws InterruptedException {
        LaneResults results = new LaneResults(broker, ACK_SECONDS);
        RunLeaseKeeper keeper = new RunLeaseKeeper(null, results, RunDispatcherTest.EXECUTE);

        failsOnlyAfterTheNumbers(() -> {
            keeper.credentialObserved(OBSERVED);
            results.emit(FAILED);
        });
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
    void theFailureOfAHeldBuildWaitsForItsLimitNumbers() throws InterruptedException {
        WorkRunWorker worker = buildWorker();

        failsOnlyAfterTheNumbers(() -> {
            new HeldBuildObserver(worker, null).credentialObserved(OBSERVED);
            worker.results.report(FAILED);
        });
    }
}
