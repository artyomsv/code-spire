package dev.codespire.runworker;

import io.quarkus.runtime.Quarkus;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * Stops this worker when it has not written its lease heartbeat for longer than the limit ({@link HeartbeatLiveness}).
 *
 * <p>Docker Compose has no liveness probe, so the worker ends itself and the service's {@code restart: unless-stopped}
 * starts a new process, which gets the whole limit again. The stop is Quarkus' normal shutdown, so
 * {@link ReadOnlyRunShutdown} still ends the open read-only runs within its budget. It fires once per process.
 *
 * <p>A timer of its own, not a step of the heartbeat: the heartbeat skips while a tick is stuck on the database, which
 * is the case this exists for.
 */
@ApplicationScoped
public class HeartbeatSelfExit {

    /** The exit code of a worker that stopped because it could not write its heartbeat. */
    static final int EXIT_CODE = 3;

    private static final Logger LOG = Logger.getLogger(HeartbeatSelfExit.class);

    @ConfigProperty(name = "spire.run.heartbeat-self-exit")
    HeartbeatSelfExitMode mode;

    @Inject
    HeartbeatLiveness heartbeat;

    /** How the process is ended; a test replaces it. */
    IntConsumer exit = Quarkus::asyncExit;

    private final AtomicBoolean fired = new AtomicBoolean();

    @Scheduled(every = "${spire.run.lease-heartbeat}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void watch() {
        if (mode == HeartbeatSelfExitMode.OFF) {
            return;
        }
        Duration age = heartbeat.age();
        if (!heartbeat.overLimit(age) || !fired.compareAndSet(false, true)) {
            return;
        }
        LOG.errorf("the lease heartbeat has not been written for %ds, past the limit of %ds"
                + " (SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT); stopping with exit code %d so a restart can begin before a"
                + " sibling's watchdog reaps this worker's units", age.toSeconds(), heartbeat.limit().toSeconds(),
                EXIT_CODE);
        exit.accept(EXIT_CODE);
    }
}
