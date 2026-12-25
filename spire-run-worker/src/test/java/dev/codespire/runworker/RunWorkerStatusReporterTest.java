package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.reactive.messaging.kafka.Record;
import jakarta.annotation.Priority;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.apache.kafka.common.TopicPartition;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a worker says of its slots, and when. */
class RunWorkerStatusReporterTest {

    /** The default priority of an observer, which every startup check and ReadOnlyRunShutdown has. */
    private static final int DEFAULT_PRIORITY = 2500;

    /** What a busy machine may add to a wait. */
    private static final Duration TOLERANCE = Duration.ofSeconds(3);

    private final List<Record<String, RunWorkerStatus>> sent = new ArrayList<>();
    private CompletableFuture<Void> answer = CompletableFuture.completedFuture(null);
    private boolean isRefusing;

    private final List<String> said = new CopyOnWriteArrayList<>();

    private final Handler listener = new Handler() {
        @Override
        public void publish(LogRecord entry) {
            said.add(entry.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private final Logger log = Logger.getLogger(RunWorkerStatusReporter.class.getName());

    @BeforeEach
    void listen() {
        log.addHandler(listener);
    }

    @AfterEach
    void stopListening() {
        log.removeHandler(listener);
    }

    private long now;

    /** A worker that reads two partitions and works on nothing. */
    private RunWorkerStatusReporter reporter(String runtime) {
        RunWorkerStatusReporter reporter = withoutPartitions(runtime);
        assign(reporter, 4, 1);
        return reporter;
    }

    private static void assign(RunWorkerStatusReporter reporter, int... partitions) {
        reporter.partitions.onPartitionsAssigned(null, IntStream.of(partitions)
                .mapToObj(partition -> new TopicPartition("TEST-topic", partition)).toList());
    }

    private RunWorkerStatusReporter withoutPartitions(String runtime) {
        RunWorkerStatusReporter reporter = new RunWorkerStatusReporter();
        reporter.leases = new WorkspaceLeases();
        reporter.nanoTime = () -> now;
        reporter.hand = new WorkInHand();
        reporter.laneWork = new BuildLaneWork();
        reporter.partitions = new WorkPartitions();
        reporter.partitions.status = reporter;
        reporter.partitions.leases = reporter.leases;
        reporter.buildLane = BuildLaneTest.lane("on");
        reporter.slots = new BuildSlots();
        reporter.slots.hand = reporter.hand;
        reporter.slots.setting = "3";
        reporter.slots.buildLane = reporter.buildLane;
        reporter.runtimeName = Optional.of(runtime);
        reporter.statuses = new Emitter<>() {
            @Override public CompletionStage<Void> send(Record<String, RunWorkerStatus> status) {
                if (isRefusing) {
                    throw new IllegalStateException("TEST the buffer is full");
                }
                sent.add(status);
                return answer;
            }
            @Override public <M extends Message<? extends Record<String, RunWorkerStatus>>> void send(M message) {
                throw new UnsupportedOperationException();
            }
            @Override public void complete() { }
            @Override public void error(Exception failure) { }
            @Override public boolean isCancelled() { return false; }
            @Override public boolean hasRequests() { return true; }
        };
        return reporter;
    }

    private List<Integer> slotsSent() {
        return sent.stream().map(status -> status.value().buildSlots()).toList();
    }

    @Test
    void theFirstStatusWaitsForTheStartupChecks() {
        RunWorkerStatusReporter reporter = reporter("docker");

        reporter.report();
        assertEquals(List.of(), slotsSent(), "a worker that may still refuse to start does not count");

        reporter.started(new StartupEvent());
        reporter.report();
        assertEquals(List.of(3, 3), slotsSent());
        RunWorkerStatus status = sent.getFirst().value();
        assertEquals(reporter.leases.ownerId(), status.workerId());
        assertEquals(status.workerId(), sent.getFirst().key(), "one worker's statuses keep their order");
        assertEquals("DOCKER", status.arm());
    }

    @Test
    void aKubernetesWorkerSaysSo() {
        reporter("kubernetes").started(new StartupEvent());

        assertEquals("KUBERNETES", sent.getFirst().value().arm());
    }

    @Test
    void aStoppingWorkerSaysZeroAndNothingAfterIt() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());

        reporter.stopping(new ShutdownEvent());
        reporter.report();

        assertEquals(List.of(3, 0), slotsSent());
    }

    private RunWorkerStatus last() {
        return sent.getLast().value();
    }

    /** Null would mark it as an older worker. */
    @Test
    void aStatusSaysWhatItReadsAndWhatItHas() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        assertEquals(List.of(1, 4), last().partitions(), "assigned before the start, and told after it");
        assertEquals(List.of(), last().holds());
        assertEquals(false, last().stopped());

        reporter.laneWork.enter(DraftDispatchTest.DRAFT);
        reporter.report();

        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds());
    }

    @Test
    void aDrainingWorkerReadsNothingAndKeepsWhatItHas() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        reporter.laneWork.enter(DraftDispatchTest.DRAFT);

        reporter.hand.drain();
        reporter.report();

        assertEquals(0, last().buildSlots());
        assertEquals(List.of(), last().partitions());
        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds());
        assertEquals(false, last().stopped(), "it finishes what it has");
    }

    @Test
    void aStoppingWorkerSaysSoWithWhatItLeaves() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        reporter.laneWork.enter(DraftDispatchTest.DRAFT);

        reporter.stopping(new ShutdownEvent());
        reporter.laneWork.leave(DraftDispatchTest.DRAFT);
        reporter.report();

        assertEquals(true, last().stopped());
        assertEquals(List.of(), last().partitions());
        assertEquals(List.of(DraftDispatchTest.DRAFT.runId()), last().holds(), "its pods are still there");
    }

    @Test
    void theFirstStatusWaitsForAPartition() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        reporter.started(new StartupEvent());
        assertEquals(0, sent.size(), "several workers that start at once would all say that they read none");

        assign(reporter);
        assertEquals(0, sent.size(), "the broker gave it nothing yet");
        assign(reporter, 7);

        assertEquals(List.of(7), last().partitions());
    }

    @Test
    void aWorkerThatGetsNoPartitionIsHeardAtTheFirstTickAfter55Seconds() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        now = -Duration.ofSeconds(10).toNanos();
        reporter.started(new StartupEvent());
        now += Duration.ofSeconds(54).toNanos();
        reporter.report();
        assertEquals(0, sent.size());

        now += Duration.ofSeconds(1).toNanos();
        reporter.report();

        assertEquals(List.of(), last().partitions());
        assertEquals(3, last().buildSlots());
    }

    @Test
    void aWorkerWithItsLaneOffWaitsForNoPartition() {
        RunWorkerStatusReporter reporter = withoutPartitions("docker");
        reporter.buildLane.setting = "off";

        reporter.started(new StartupEvent());

        assertEquals(0, last().buildSlots());
        assertEquals(List.of(), last().partitions());
    }

    @Test
    void theStatusesAreNumberedFromOne() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        reporter.report();
        reporter.stopping(new ShutdownEvent());

        assertEquals(List.of(1L, 2L, 3L), sent.stream().map(status -> status.value().sequence()).toList());
    }

    @Test
    void aBrokerThatDoesNotAnswerHoldsTheStopForHalfASecond() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());
        answer = new CompletableFuture<>();
        long began = System.nanoTime();

        reporter.stopping(new ShutdownEvent());

        Duration waited = Duration.ofNanos(System.nanoTime() - began);
        assertTrue(waited.compareTo(RunWorkerStatusReporter.STOP_WAIT) >= 0, "the broker gets its time: " + waited);
        assertTrue(waited.compareTo(RunWorkerStatusReporter.STOP_WAIT.plus(TOLERANCE)) < 0, "and no more: " + waited);
    }

    @Test
    void aRefusedSendIsNotThrownAndIsLoggedOnce() {
        RunWorkerStatusReporter reporter = reporter("docker");
        isRefusing = true;

        assertDoesNotThrow(() -> reporter.started(new StartupEvent()));
        assertEquals(1, said.size());
        assertTrue(said.getFirst().contains("the next one follows"), said.getFirst());
        said.clear();
        assertDoesNotThrow(() -> reporter.stopping(new ShutdownEvent()));
        assertEquals(1, said.size());
        assertTrue(said.getFirst().contains("last status"), said.getFirst());
    }

    /** The broker's own answer comes later, on another thread. */
    @Test
    void aStatusThatTheBrokerRefusesLaterIsLogged() {
        answer = new CompletableFuture<>();
        reporter("docker").started(new StartupEvent());
        assertEquals(List.of(), said);

        answer.completeExceptionally(new IllegalStateException("TEST refused"));

        assertEquals(1, said.size());
    }

    @Test
    void theStartComesAfterTheChecksAndTheStopBeforeTheRunsEnd() throws NoSuchMethodException {
        assertTrue(priorityOf("started", StartupEvent.class) > DEFAULT_PRIORITY);
        assertTrue(priorityOf("stopping", ShutdownEvent.class) < DEFAULT_PRIORITY);
    }

    private static int priorityOf(String method, Class<?> event) throws NoSuchMethodException {
        Method observer = RunWorkerStatusReporter.class.getDeclaredMethod(method, event);
        return observer.getParameters()[0].getAnnotation(Priority.class).value();
    }
}
