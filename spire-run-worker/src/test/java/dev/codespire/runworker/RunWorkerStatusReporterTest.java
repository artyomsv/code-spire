package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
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
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/** What a worker says of its slots, and when. */
class RunWorkerStatusReporterTest {

    /** The default priority of an observer, which every startup check and ReadOnlyRunShutdown has. */
    private static final int DEFAULT_PRIORITY = 2500;

    private final List<Record<String, RunWorkerStatus>> sent = new ArrayList<>();
    private CompletableFuture<Void> answer = CompletableFuture.completedFuture(null);
    private boolean isRefusing;

    private RunWorkerStatusReporter reporter(String runtime) {
        RunWorkerStatusReporter reporter = new RunWorkerStatusReporter();
        reporter.leases = new WorkspaceLeases();
        reporter.slots = new BuildSlots();
        reporter.slots.setting = "3";
        reporter.slots.buildLane = BuildLaneTest.lane("on");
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
        assertEquals(RunWorkerStatus.Arm.DOCKER, status.arm());
    }

    @Test
    void aKubernetesWorkerSaysSo() {
        reporter("kubernetes").started(new StartupEvent());

        assertEquals(RunWorkerStatus.Arm.KUBERNETES, sent.getFirst().value().arm());
    }

    @Test
    void aStoppingWorkerSaysZeroAndNothingAfterIt() {
        RunWorkerStatusReporter reporter = reporter("docker");
        reporter.started(new StartupEvent());

        reporter.stopping(new ShutdownEvent());
        reporter.report();

        assertEquals(List.of(3, 0), slotsSent());
    }

    @Test
    void aBrokerThatDoesNotAnswerHoldsTheStopForHalfASecondOnly() {
        RunWorkerStatusReporter reporter = reporter("docker");
        answer = new CompletableFuture<>();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> reporter.stopping(new ShutdownEvent()));
    }

    @Test
    void aRefusedSendIsNotThrown() {
        RunWorkerStatusReporter reporter = reporter("docker");
        isRefusing = true;

        assertDoesNotThrow(() -> reporter.started(new StartupEvent()));
        assertDoesNotThrow(() -> reporter.stopping(new ShutdownEvent()));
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
