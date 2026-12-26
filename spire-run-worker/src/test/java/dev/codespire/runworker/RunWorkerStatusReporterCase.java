package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkerStatus;
import io.smallrye.reactive.messaging.kafka.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.IntStream;
import org.apache.kafka.common.TopicPartition;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;

/** A reporter whose broker, clock and slots are of the test. */
abstract class RunWorkerStatusReporterCase {

    final List<Record<String, RunWorkerStatus>> sent = new ArrayList<>();
    CompletableFuture<Void> answer = CompletableFuture.completedFuture(null);
    boolean isRefusing;

    long now;

    /** A worker that reads two partitions and works on nothing. */
    RunWorkerStatusReporter reporter(String runtime) {
        RunWorkerStatusReporter reporter = withoutPartitions(runtime);
        assign(reporter, 4, 1);
        return reporter;
    }

    static void assign(RunWorkerStatusReporter reporter, int... partitions) {
        reporter.partitions.onPartitionsAssigned(null, IntStream.of(partitions)
                .mapToObj(partition -> new TopicPartition("TEST-topic", partition)).toList());
    }

    RunWorkerStatusReporter withoutPartitions(String runtime) {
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
        reporter.host = TestHosts.of(new HeldBuildArm(new ArrayList<>(), new ArrayList<>()), TestHosts.APPLICATION);
        reporter.statuses = broker();
        return reporter;
    }

    /** Keeps what is sent, and answers as the test says. */
    private Emitter<Record<String, RunWorkerStatus>> broker() {
        return new Emitter<>() {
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
    }

    RunWorkerStatus last() {
        return sent.getLast().value();
    }
}
