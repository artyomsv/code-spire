package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkerStatus;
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
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

/**
 * Tells the orchestrator how many factory runs this worker takes at once ({@code cs.run-worker-status}). The
 * orchestrator keeps the rest of the work in its database, and forgets a worker it has not heard for 90 seconds.
 *
 * <p>The first status goes out after every startup check, so a worker that refuses to start never counts. A stopping
 * worker says 0 and then nothing more: a tick that is already under way must not put the slots back, so the
 * methods share one lock.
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

    private static final Logger LOG = Logger.getLogger(RunWorkerStatusReporter.class);

    @Inject
    @Channel("run-worker-status-out")
    Emitter<Record<String, RunWorkerStatus>> statuses;

    @Inject
    WorkspaceLeases leases;

    @Inject
    BuildSlots slots;

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    private boolean isStarted;

    private boolean isStopping;

    /** The number of the last status. The methods share one lock, so the numbers go out in order. */
    private long sequence;

    synchronized void started(@Observes @Priority(AFTER_THE_CHECKS) StartupEvent event) {
        isStarted = true;
        report();
    }

    @Scheduled(every = "${spire.run.status-interval}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public synchronized void report() {
        if (isStarted && !isStopping) {
            send(slots.offered()).whenComplete(RunWorkerStatusReporter::logUnsent);
        }
    }

    synchronized void stopping(@Observes @Priority(BEFORE_THE_RUNS_END) ShutdownEvent event) {
        isStopping = true;
        try {
            send(0).get(STOP_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException notTaken) {
            LOG.warnf(notTaken, "the broker did not take this worker's last status; the orchestrator counts its slots"
                    + " until it has not heard it for 90 s");
        }
    }

    /** Logs nothing: the caller knows whether another status follows. */
    private CompletableFuture<Void> send(int buildSlots) {
        try {
            String arm = WorkerRuntimes.selected(runtimeName.orElse(null)).name();
            RunWorkerStatus status = new RunWorkerStatus(leases.ownerId(), arm, buildSlots, ++sequence, Instant.now());
            return statuses.send(Record.of(status.workerId(), status)).toCompletableFuture();
        } catch (RuntimeException refused) {
            return CompletableFuture.failedFuture(refused);
        }
    }

    private static void logUnsent(Void taken, Throwable refused) {
        if (refused != null) {
            LOG.warnf(refused, "this worker's status was not sent; the next one follows");
        }
    }
}
