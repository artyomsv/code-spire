package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.kafka.Record;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

/**
 * Tells the orchestrator how many factory runs this worker takes at once, which ones it has and which partitions it reads
 * ({@code cs.run-worker-status}). The orchestrator keeps the rest of the work in its database, and forgets a worker it
 * has not heard for 90 seconds.
 *
 * <p>The first status goes out after every startup check, so a worker that refuses to start never counts, and after the
 * broker gave this worker a partition: several workers that start at once would else all say that they read none. A
 * stopping worker says 0 and then nothing more: a tick that is already under way must not put the slots back, so the
 * methods share one lock. The lists are read under it too, so a later status never has an older list.
 *
 * <p>Never throws. A status that was not sent costs one interval, and the next one says the same.
 */
@ApplicationScoped
public class RunWorkerStatusReporter {

    /** How long a stopping worker waits for the broker to take its last status. {@link StopTime} counts it. */
    static final Duration STOP_WAIT = Duration.ofMillis(500);

    /** After the startup checks, which have the default priority or an earlier one. */
    static final int AFTER_THE_CHECKS = Interceptor.Priority.LIBRARY_AFTER;

    /** Before {@link ReadOnlyRunShutdown}, which has the default priority and may take most of the stop. */
    static final int BEFORE_THE_RUNS_END = Interceptor.Priority.APPLICATION;

    /**
     * How long the first status waits for a partition. A worker that never gets one, because there are fewer than
     * workers, must be heard too. The next tick after it sends the status, so that is 55 to 85 s after the start. Not
     * shorter: the partitions of a dead worker move only after about 45 s.
     */
    static final Duration FIRST_PARTITION = Duration.ofSeconds(55);

    private static final Logger LOG = Logger.getLogger(RunWorkerStatusReporter.class);

    @Inject
    @Channel("run-worker-status-out")
    Emitter<Record<String, RunWorkerStatus>> statuses;

    @Inject
    WorkspaceLeases leases;

    @Inject
    BuildSlots slots;

    @Inject
    BuildLane buildLane;

    @Inject
    WorkInHand hand;

    @Inject
    BuildLaneWork laneWork;

    @Inject
    WorkPartitions partitions;

    @Inject
    RunHost host;

    /** A test moves it. */
    LongSupplier nanoTime = System::nanoTime;

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    private boolean isStarted;

    private long startedAt;

    private boolean isStopping;

    /** The number of the last status. The methods share one lock, so the numbers go out in order. */
    private long sequence;

    synchronized void started(@Observes @Priority(AFTER_THE_CHECKS) StartupEvent event) {
        isStarted = true;
        startedAt = nanoTime.getAsLong();
        report();
    }

    @Scheduled(every = "${spire.run.status-interval}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public synchronized void report() {
        if (isStarted && !isStopping && knowsItsPartitions()) {
            send(slots.offered()).whenComplete(RunWorkerStatusReporter::logUnsent);
        }
    }

    private boolean knowsItsPartitions() {
        return !buildLane.isOn() || partitions.wereAssigned()
                || nanoTime.getAsLong() - startedAt >= FIRST_PARTITION.toNanos();
    }

    synchronized void stopping(@Observes @Priority(BEFORE_THE_RUNS_END) ShutdownEvent event) {
        isStopping = true;
        try {
            send(0).get(STOP_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException notTaken) {
            LOG.warnf("the broker did not take this worker's last status (%s); the orchestrator counts its slots"
                    + " until it has not heard it for 90 s", RunTopics.kindsOf(notTaken));
        }
    }

    /** Logs nothing: the caller knows whether another status follows. */
    private CompletableFuture<Void> send(int buildSlots) {
        try {
            RuntimeType arm = WorkerRuntimes.selected(runtimeName.orElse(null));
            // A worker that takes nothing new reads nothing, whatever the broker still says.
            List<Integer> read = isStopping || hand.isDraining() ? List.of() : partitions.now();
            RunWorkerStatus status = new RunWorkerStatus(leases.ownerId(), arm.name(), buildSlots, ++sequence, Instant.now(),
                    read, laneWork.ids(), isStopping, host.id(), WorkerRuntimes.toolImages(arm));
            return statuses.send(Record.of(status.workerId(), status)).toCompletableFuture();
        } catch (RuntimeException refused) {
            return CompletableFuture.failedFuture(refused);
        }
    }

    private static void logUnsent(Void taken, Throwable refused) {
        if (refused != null) {
            LOG.warnf("this worker's status was not sent (%s); the next one follows", RunTopics.kindsOf(refused));
        }
    }
}
