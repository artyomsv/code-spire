package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * How long ago this worker last wrote its lease heartbeat, and whether that is too long to stay alive
 * (artyomsv/code-spire#555).
 *
 * <p>A sibling's watchdog reaps a lease whose heartbeat is older than the stale horizon, live or not. A worker that is
 * alive but cannot write the database would keep running units its sibling is already reaping, and a run could get two
 * results. So a worker whose heartbeat has not been written for {@link #limit} stops being live: Kubernetes restarts it
 * on its liveness probe ({@link HeartbeatLivenessCheck}), Compose on its exit ({@link HeartbeatSelfExit}), both before
 * the sibling's sweep can see the lease as stale.
 *
 * <p>Until the first heartbeat is written the age counts from this process's start, so a new process always gets the
 * whole limit. A heartbeat that matched no lease still counts: the database ran the {@code UPDATE}, and Postgres
 * refuses an {@code UPDATE} on a read-only connection whether or not a row matches.
 */
@ApplicationScoped
public class HeartbeatLiveness {

    static final String LIMIT_VARIABLE = "SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT";

    /** Three liveness probes of 15 s (the chart's period and Kubernetes' default failure threshold), plus margin. */
    static final Duration PROBE_ALLOWANCE = Duration.ofSeconds(60);

    /**
     * What the process gets for the stop itself: the chart's terminationGracePeriodSeconds less
     * {@code runWorker.drainSeconds}, the terminationGracePeriodSeconds of its probes, and Compose's stop_grace_period.
     */
    static final Duration STOP_GRACE = Duration.ofSeconds(90);

    @ConfigProperty(name = "spire.run.heartbeat-liveness-limit")
    Duration limit;

    @ConfigProperty(name = "spire.run.orphan-stale-after-seconds")
    long staleAfterSeconds;

    @ConfigProperty(name = "spire.run.shutdown-budget")
    Duration shutdownBudget;

    /** How often the heartbeat is written, and how often {@link HeartbeatSelfExit} looks. */
    @ConfigProperty(name = "spire.run.lease-heartbeat")
    Duration heartbeatEvery;

    Clock clock = Clock.systemUTC();

    /**
     * Both times in one value: a recovery that saw the last heartbeat after a gap and the row from before it would call other
     * hosts lost at once.
     *
     * @param last        the last successful heartbeat write, or the process start before the first one
     * @param steadySince the first heartbeat of the present row of them: no two of it were further apart than the limit. Null
     *                    before one
     */
    private record Beats(Instant last, Instant steadySince) {
    }

    /** Null before startup. */
    private final AtomicReference<Beats> beats = new AtomicReference<>();

    /** Before the messaging channels start, so a worker that is refused takes no run from the one that goes on. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        verify(new Timings(limit, heartbeatEvery, shutdownBudget), Duration.ofSeconds(staleAfterSeconds));
    }

    /** Not with the check: a self-check of the cluster may take minutes after it, and no heartbeat is written meanwhile. */
    void started(@Observes StartupEvent event) {
        beats.compareAndSet(null, new Beats(clock.instant(), null));
    }

    /**
     * Refuses a limit that cannot end this worker before a sibling's watchdog reaps its leases: the limit, the time to
     * notice it, the stop budget and the stop grace must all fit inside the stale horizon.
     */
    static void verify(Timings timings, Duration staleAfter) {
        Duration limit = timings.limit();
        if (limit.isZero() || limit.isNegative()) {
            throw new IllegalStateException("spire.run.heartbeat-liveness-limit (" + LIMIT_VARIABLE + ") is " + limit
                    + "; a non-positive limit ends a healthy worker at once. Set a positive duration, for example 5m.");
        }
        Duration notice = timings.notice();
        Duration needed = limit.plus(notice).plus(timings.shutdownBudget()).plus(STOP_GRACE);
        if (needed.compareTo(staleAfter) >= 0) {
            throw new IllegalStateException(LIMIT_VARIABLE + " (" + limit.toSeconds() + "s) + the time to notice it,"
                    + " the larger of the liveness probes (" + PROBE_ALLOWANCE.toSeconds()
                    + "s) and SPIRE_RUN_LEASE_HEARTBEAT (" + timings.heartbeatEvery().toSeconds() + "s), "
                    + notice.toSeconds() + "s + SPIRE_RUN_SHUTDOWN_BUDGET (" + timings.shutdownBudget().toSeconds()
                    + "s) + stop grace (" + STOP_GRACE.toSeconds() + "s) = " + needed.toSeconds()
                    + "s, which is not below SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS (" + staleAfter.toSeconds()
                    + "s): a worker that cannot write its heartbeat would still run when a sibling reaps its units."
                    + " Lower the limit or raise the stale horizon.");
        }
    }

    /**
     * The durations the startup refusal adds up.
     *
     * @param heartbeatEvery how often {@link HeartbeatSelfExit} looks, so under Compose a past limit may be noticed up to
     *                       one whole interval late; the watchdog allows it up to a quarter of the stale horizon
     */
    record Timings(Duration limit, Duration heartbeatEvery, Duration shutdownBudget) {

        /** How long after the limit the worker may still run before its stop begins. */
        Duration notice() {
            return heartbeatEvery.compareTo(PROBE_ALLOWANCE) > 0 ? heartbeatEvery : PROBE_ALLOWANCE;
        }
    }

    /** A heartbeat statement ran: the database answered a write. */
    public void written() {
        Instant now = clock.instant();
        beats.updateAndGet(before -> new Beats(now, isSteady(before, now) ? before.steadySince() : now));
    }

    private boolean isSteady(Beats before, Instant now) {
        return before != null && before.steadySince() != null && !overLimit(Duration.between(before.last(), now));
    }

    /**
     * Whether this worker wrote its heartbeat for that long, and still does: after a gap the next write is what ends the row
     * of them, and a pass can come before it. When the database was away, every other worker looks silent too.
     * So nobody is called lost before the others had this time to come back.
     */
    public boolean isSteadyFor(Duration time) {
        Instant now = clock.instant();
        Beats seen = beats.get();
        return isSteady(seen, now) && !seen.steadySince().plus(time).isAfter(now);
    }

    /** How long since the last heartbeat write, or since startup before the first; zero before startup. */
    public Duration age() {
        Instant now = clock.instant();
        Beats seen = beats.get();
        return seen == null ? Duration.ZERO : Duration.between(seen.last(), now);
    }

    /** Whether {@code age} is past the limit, so this worker must stop being live. */
    public boolean overLimit(Duration age) {
        return age.compareTo(limit) > 0;
    }

    public Duration limit() {
        return limit;
    }
}
