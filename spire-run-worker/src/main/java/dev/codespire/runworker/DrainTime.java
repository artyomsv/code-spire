package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Duration;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Refuses a worker whose drain would be cut before its longest run could end (artyomsv/code-spire#678). The chart gives a
 * pod that long to drain when it is replaced, and says so in {@code SPIRE_RUN_DRAIN_SECONDS}. The new pod is then never
 * ready, so the old one stays and goes on working.
 *
 * <p>0 means that nothing asks this worker to drain before it is stopped, as on Docker.
 */
@ApplicationScoped
public class DrainTime {

    static final String VARIABLE = "SPIRE_RUN_DRAIN_SECONDS";

    /** The most that {@code spire-drain} takes. It refuses a larger number, and the pod's stop would then cut every run. */
    static final long MOST = 99_999;

    @ConfigProperty(name = "spire.run.drain-seconds")
    long seconds;

    @Inject
    RunAckBudget budget;

    /** Before the messaging channels start, so a worker that is refused takes no run from the one that goes on. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        if (seconds != 0) {
            verify(seconds, budget.longestRun());
        }
    }

    static void verify(long seconds, Duration longestRun) {
        if (seconds > MOST) {
            throw new IllegalStateException(VARIABLE + " (the chart's runWorker.drainSeconds) is " + seconds
                    + "s, and spire-drain takes " + MOST + " at most. Set runWorker.drainSeconds to " + MOST + " or less.");
        }
        long least = longestRun.plusSeconds(1).minusNanos(1).toSeconds(); // Rounded up.
        if (seconds < least) {
            throw new IllegalStateException(VARIABLE + " (the chart's runWorker.drainSeconds) is " + seconds
                    + "s, and one run or seat sign-in may take " + least + "s with this worker's time limits: a deploy"
                    + " would cut it. Set runWorker.drainSeconds to " + least + " or more, or to 0 for a"
                    + " deploy that does not wait for running work.");
        }
    }
}
