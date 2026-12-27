package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Makes the two run pools before the messaging library does, so that a run may hold its thread as long as its lane
 * allows without a warning.
 *
 * <p>A pool thread waits for its whole run, and Vert.x warns about a thread that is busy for longer than its pool's
 * limit, every 2 seconds and with a stack. The library makes each pool with the limit of the whole process (60 s) and has
 * no setting for another one. Vert.x keeps named pools by name and never changes one that exists, so the pool made here
 * is the pool the library gets. Every other thread keeps the process's limit.
 *
 * <p>The limit is the age a waiting record of the lane may reach: {@link RunAckBudget} refuses to start when a run could
 * take longer. A thread that is busy past it is stuck, and is warned about.
 */
@ApplicationScoped
public class RunSlotPools {

    static final String BUILDS = "build-runs";

    static final String REVIEWS = "review-runs";

    /** The channels start at {@code LIBRARY_BEFORE} and may make a pool at once; {@link BuildSlots} checks its size first. */
    private static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 5;

    @Inject
    Vertx vertx;

    @ConfigProperty(name = "smallrye.messaging.worker.build-runs.max-concurrency")
    int buildSlots;

    @ConfigProperty(name = "smallrye.messaging.worker.review-runs.max-concurrency")
    int reviewSlots;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + RunAckBudget.DEFAULT_MAX_AGE_MS)
    long buildMaxAgeMs;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.throttled.unprocessed-record-max-age.ms",
            defaultValue = "" + RunAckBudget.DEFAULT_MAX_AGE_MS)
    long reviewMaxAgeMs;

    /** Referred to for the worker's life: Vert.x keeps only a weak reference to what it must close at its end. */
    private final List<WorkerExecutor> made = new ArrayList<>();

    void make(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        make(vertx, new Pool(BUILDS, buildSlots, Duration.ofMillis(buildMaxAgeMs))).ifPresent(made::add);
        make(vertx, new Pool(REVIEWS, reviewSlots, Duration.ofMillis(reviewMaxAgeMs))).ifPresent(made::add);
    }

    /** @param longestRun how long one task may hold its thread before Vert.x warns */
    record Pool(String name, int slots, Duration longestRun) {
    }

    /** Vert.x closes the pool when it closes. A size or a limit that Vert.x refuses is left to the library, as before. */
    static Optional<WorkerExecutor> make(Vertx vertx, Pool pool) {
        if (pool.slots() < 1 || pool.longestRun().toMillis() < 1) {
            return Optional.empty();
        }
        return Optional.of(vertx.createSharedWorkerExecutor(pool.name(), pool.slots(), pool.longestRun().toMillis(),
                TimeUnit.MILLISECONDS));
    }
}
