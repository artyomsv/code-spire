package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import io.smallrye.reactive.messaging.kafka.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.kafka.common.errors.NotLeaderOrFollowerException;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The short form says that the run failed, so it may stand in only for a result that can never be sent as it is. */
class LaneResultsTest {

    private static final RunResult FULL = new RunResult.RunFinished("run::github:TEST-WS/TEST-REPO:TEST-lane:1",
            "refs/heads/TEST-branch", List.of("TEST-file"), List.of(), null, false, List.of());

    private final List<String> asked = new ArrayList<>();

    /** No wait for an answer that never comes: the limit is over at once. */
    private boolean isTakenWhen(Function<RunResult, CompletionStage<Void>> broker) {
        return new LaneResults(new RunDispatcherTest.FakeEmitter() {
            @Override
            public CompletionStage<Void> send(Record<String, RunResult> record) {
                asked.add(record.value().getClass().getSimpleName());
                return broker.apply(record.value());
            }
        }, 0).emit(FULL);
    }

    private static CompletionStage<Void> refusesTheFull(RunResult result, Throwable refusal) {
        return result == FULL ? CompletableFuture.failedFuture(refusal) : CompletableFuture.completedFuture(null);
    }

    @Test
    void aBrokerThatDoesNotAnswerIsNotToldThatTheRunFailed() {
        assertFalse(isTakenWhen(result -> new CompletableFuture<>()));

        assertEquals(List.of("RunFinished"), asked);
    }

    /** An unknown failure says nothing about the record either. */
    static Stream<Throwable> failuresOfTheBroker() {
        return Stream.of(new NotLeaderOrFollowerException("TEST retriable"), new IllegalStateException("TEST unknown"));
    }

    @ParameterizedTest
    @MethodSource("failuresOfTheBroker")
    void aFailureOfTheBrokerKeepsTheFullResult(Throwable failure) {
        assertFalse(isTakenWhen(result -> refusesTheFull(result, failure)));

        assertEquals(List.of("RunFinished"), asked);
    }

    static Stream<Throwable> refusalsOfTheRecord() {
        return Stream.of(new RecordTooLargeException("TEST"), new RecordBatchTooLargeException("TEST"),
                new SerializationException("TEST"), new IllegalStateException(new RecordTooLargeException("TEST wrapped")),
                new CompletionException(new RecordTooLargeException("TEST wrapped")));
    }

    @ParameterizedTest
    @MethodSource("refusalsOfTheRecord")
    void aRecordThatCanNeverBeSentIsReplacedByTheShortForm(Throwable refusal) {
        assertTrue(isTakenWhen(result -> refusesTheFull(result, refusal)));

        assertEquals(List.of("RunFinished", "RunFailed"), asked);
    }

    /** A channel can refuse before it gives an answer. */
    @Test
    void aRefusalThatIsThrownIsReadToo() {
        assertTrue(isTakenWhen(result -> {
            if (result == FULL) {
                throw new IllegalStateException(new RecordTooLargeException("TEST"));
            }
            return CompletableFuture.completedFuture(null);
        }));

        assertEquals(List.of("RunFinished", "RunFailed"), asked);
    }

    @Test
    void aShortFormThatIsNotTakenIsNotReported() {
        assertFalse(isTakenWhen(result -> CompletableFuture.failedFuture(new RecordTooLargeException("TEST"))));

        assertEquals(List.of("RunFinished", "RunFailed"), asked);
    }
}
