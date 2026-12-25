package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Duration;
import java.util.List;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Refuses a worker whose stop would not fit in the time it gets before it is killed.
 *
 * <p>A stop has three parts, one after the other. First {@link RunWorkerStatusReporter} says that this worker has no
 * slot, and waits at most {@link RunWorkerStatusReporter#STOP_WAIT} for the broker. Then the sign-ins and the read-only runs
 * end ({@link HarnessSignInWorker}, {@link ReadOnlyRunShutdown}), both within the one {@link StopDeadline}. Then the messaging library waits for the threads of the two run pools, and after
 * {@code shutdown-timeout} interrupts them. The interrupt must come before the kill: it is what lets a build's thread
 * end while the database is still there, and it ends the wait of the whole stop.
 *
 * <p>After these the library closes its Kafka clients, which has {@link #CLOSES}. With the broker away it can take
 * longer, and the kill then comes in the middle of it. The builds are interrupted by then. What nobody waited for can be lost: a result that was sent again
 * ({@link OwedResults}), the result of a run that was refused, and the last lines of a transcript.
 *
 * <p>With a drain set ({@link DrainTime}) a fourth part comes first. A restart by the liveness probe runs the drain's
 * script and the stop in the same time, and the worker needs a moment to answer that it does not drain.
 */
@ApplicationScoped
public class StopTime {

    /** The script starts, the worker looks once a second for the question, and the script as often for the answer. */
    static final Duration DRAIN_ANSWER = Duration.ofSeconds(3);

    /**
     * One {@code close-timeout} of each producer (10 s for the results of runs, 2 s for each of the five others) and some
     * time for the consumers. A producer may take twice its timeout, so this is not the most that they can take.
     */
    static final Duration CLOSES = Duration.ofSeconds(30);

    @ConfigProperty(name = "spire.run.shutdown-budget")
    Duration budget;

    @ConfigProperty(name = "smallrye.messaging.worker.review-runs.shutdown-timeout")
    long reviewTimeoutMs;

    @ConfigProperty(name = "smallrye.messaging.worker.review-runs.shutdown-check-interval")
    long reviewIntervalMs;

    @ConfigProperty(name = "smallrye.messaging.worker.build-runs.shutdown-timeout")
    long buildTimeoutMs;

    @ConfigProperty(name = "smallrye.messaging.worker.build-runs.shutdown-check-interval")
    long buildIntervalMs;

    @ConfigProperty(name = "spire.run.drain-seconds")
    long drainSeconds;

    /** Before the messaging channels start, so a worker that is refused takes no run from the one that goes on. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        verify(budget, drainAnswer(drainSeconds), List.of(
                new PoolStop(Duration.ofMillis(reviewTimeoutMs), Duration.ofMillis(reviewIntervalMs)),
                new PoolStop(Duration.ofMillis(buildTimeoutMs), Duration.ofMillis(buildIntervalMs))));
    }

    /** Nothing runs before the stop when no drain is set. */
    static Duration drainAnswer(long drainSeconds) {
        return drainSeconds == 0 ? Duration.ZERO : DRAIN_ANSWER;
    }

    /** How long the library waits for one pool, and how often it looks. */
    record PoolStop(Duration timeout, Duration checkInterval) {
    }

    /**
     * The pools share one clock, so the longest timeout counts once. The library looks at one pool after another and
     * may notice each timeout one interval late, so every interval counts.
     */
    static void verify(Duration budget, Duration drainAnswer, List<PoolStop> pools) {
        Duration waits = pools.stream().map(PoolStop::timeout).max(Duration::compareTo).orElse(Duration.ZERO);
        Duration looks = pools.stream().map(PoolStop::checkInterval).reduce(Duration.ZERO, Duration::plus);
        Duration needed = budget.plus(RunWorkerStatusReporter.STOP_WAIT).plus(waits).plus(looks).plus(drainAnswer)
                .plus(CLOSES);
        if (needed.compareTo(HeartbeatLiveness.STOP_GRACE) >= 0) {
            throw new IllegalStateException("spire.run.shutdown-budget (SPIRE_RUN_SHUTDOWN_BUDGET, " + budget.toSeconds()
                    + "s) + the wait for the last status (" + RunWorkerStatusReporter.STOP_WAIT.toMillis()
                    + "ms) + the wait for the run pools (" + waits.toSeconds() + "s) + their check intervals ("
                    + looks.toSeconds() + "s) + the answer to a drain (" + drainAnswer.toSeconds()
                    + "s) + the close of the Kafka clients (" + CLOSES.toSeconds() + "s) = "
                    + needed.toSeconds() + "s, which is not below the stop grace ("
                    + HeartbeatLiveness.STOP_GRACE.toSeconds() + "s): the process could be killed before its last results"
                    + " are sent, or before its builds are interrupted. Lower SPIRE_RUN_SHUTDOWN_BUDGET.");
        }
    }
}
