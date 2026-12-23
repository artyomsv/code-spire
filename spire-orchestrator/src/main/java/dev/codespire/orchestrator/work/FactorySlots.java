package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.FactoryConfig;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * How many factory runs the run workers can take, and how many they have. A specification, a plan, a build, a
 * {@code /fix} and a check each hold one slot; a review never does.
 *
 * <p>Every slot comes back. A run gives its slot back when its status changes, or after {@link #holdLimit} when no
 * status ever comes (an orchestrator that died between the claim and the send leaves the run {@code queued}). A check
 * gives it back when it is answered, and {@link WorkVerifyDeadline} answers for a silent one.
 *
 * <p>A build that ended keeps its slot until its item goes on, because that makes the row of its check
 * ({@link WorkItemRunBridge}). Without this a pass between the two gives the slot to a new build, and the check waits
 * behind it. A result that cannot be applied gives the slot back after {@link #HANDOVER_LIMIT}.
 *
 * <p>No worker ever reported: there is no gate, and work is sent at once, as before the workers told their size.
 */
@ApplicationScoped
public class FactorySlots {

    static final String VARIABLE = "SPIRE_FACTORY_SLOT_HOLD_LIMIT";

    /** A worker that was silent for longer has no slots. It reports every 30 seconds. */
    static final Duration WORKER_SILENCE = Duration.ofSeconds(90);

    /**
     * How long the result of a finished build may take to be applied. It asks the tracker and the forge, so it takes
     * some seconds; when they are away it can take for ever, and a new build of another repository must not wait for them.
     */
    static final Duration HANDOVER_LIMIT = Duration.ofMinutes(2);

    /** The runs that a worker may still have. {@code awaiting_delivery} is not one: see {@link #HANDED_OVER}. */
    static final String OPEN_RUN = "r.kind NOT IN ('REVIEW','RECONCILE','FOLLOWUP')"
            + " AND r.status IN ('queued','running','dispatch_uncertain')";

    /** One bind: the hold limit in seconds. */
    static final String SLOT_ENDS_AT = "COALESCE(r.agent_started_at, r.started_at) + make_interval(secs => ?)";

    /**
     * One bind: the handover limit in seconds. The item completes the attempt of the build in the transaction that makes
     * what comes next: the check, the next step, the delivery or a gate. From then on that row counts, not the build, also
     * when {@code ready_processed} is not written yet. The late result of a stopped item completes no attempt, and only
     * {@code ready_processed} ends that one. A run that no work item asked for has no effect row and never waits here.
     */
    private static final String HANDED_OVER = "SELECT r.repository_id FROM factory_run r JOIN work_run_effect b ON b.run_id = r.run_id"
            + " JOIN work_phase_attempt a ON a.id = b.attempt_id"
            + " WHERE r.status = 'awaiting_delivery' AND NOT b.ready_processed AND a.state = 'started'"
            + " AND now() < r.work_ready_at + make_interval(secs => ?)";

    private static final String CAPACITY = "SELECT count(*), COALESCE(sum(build_slots) FILTER"
            + " (WHERE seen_at > now() - make_interval(secs => ?)), 0), now() FROM run_worker";

    private static final String IN_USE = "SELECT repository_id, count(*) FROM (SELECT r.repository_id FROM factory_run r"
            + " WHERE " + OPEN_RUN + " AND now() < " + SLOT_ENDS_AT
            + " UNION ALL " + HANDED_OVER
            + " UNION ALL SELECT w.repository_id FROM work_verify_effect e JOIN work_item w ON w.id = e.work_item_id"
            + " WHERE e.state IN ('sent','uncertain')) holders GROUP BY repository_id";

    /** The transaction holds it to its end, so the next claim counts what this one took. */
    private static final String TRY_LOCK = "SELECT pg_try_advisory_xact_lock(hashtextextended('factory-queue', 0))";

    private static final Logger LOG = Logger.getLogger(FactorySlots.class);

    @Inject
    DataSource dataSource;

    @Inject
    FactoryConfig factory;

    /** Not under spire.factory: that block is a strict mapping with many hand-written copies in tests. */
    @ConfigProperty(name = "spire.factory-slot-hold-limit")
    Duration holdLimit;

    /**
     * The slots at one moment.
     *
     * @param isGated      false when no worker ever reported: nothing is held back
     * @param capacity     the slots of every worker seen lately
     * @param inUse        the slots taken, one whose run names no repository included
     * @param byRepository the slots taken by each repository
     * @param now          the database's clock
     */
    public record Usage(boolean isGated, long capacity, int inUse, Map<UUID, Integer> byRepository, Instant now) {

        /** The free slots; without a gate there is always one. */
        public long free() {
            return isGated ? Math.max(0, capacity - inUse) : Long.MAX_VALUE;
        }

        /** Workers are known and none of them takes factory work now. */
        public boolean hasNoWorker() {
            return isGated && capacity == 0;
        }
    }

    void check(@Observes StartupEvent event) {
        // The database counts whole seconds, so a part of one would be lost without a word.
        if (holdLimit.toSeconds() < 1 || holdLimit.getNano() != 0) {
            throw new IllegalStateException(VARIABLE + " (spire.factory-slot-hold-limit) is " + holdLimit
                    + ". Set how long a run without news keeps its slot, in whole seconds, minutes or hours: for example 90m.");
        }
        if (holdLimit.toSeconds() < factory.wallClockSeconds()) {
            LOG.warnf("%s (%s s) is shorter than the longest run (SPIRE_FACTORY_WALL_CLOCK_SECONDS, %s s): a run that still"
                    + " works gives its slot back, and more runs are sent than the run workers can take.",
                    VARIABLE, holdLimit.toSeconds(), factory.wallClockSeconds());
        }
    }

    Duration holdLimit() {
        return holdLimit;
    }

    /** The counts alone. A caller that also needs the waiting rows takes both from {@link FactoryQueueView#find()}. */
    public Usage usage() {
        try (Connection c = dataSource.getConnection()) {
            return usage(c);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    public Usage usage(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(CAPACITY)) {
            ps.setLong(1, WORKER_SILENCE.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                Map<UUID, Integer> byRepository = inUse(c);
                int inUse = byRepository.values().stream().mapToInt(Integer::intValue).sum();
                return new Usage(rs.getLong(1) > 0, rs.getLong(2), inUse, byRepository, rs.getTimestamp(3).toInstant());
            }
        }
    }

    /** A run without a repository counts under the null key. */
    private Map<UUID, Integer> inUse(Connection c) throws SQLException {
        Map<UUID, Integer> inUse = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(IN_USE)) {
            ps.setLong(1, holdLimit.toSeconds());
            ps.setLong(2, HANDOVER_LIMIT.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    inUse.put(rs.getObject(1, UUID.class), rs.getInt(2));
                }
            }
        }
        return inUse;
    }

    /**
     * Whether the claim on {@code c} may take a slot for its row now. The answer is good until that transaction ends, because it
     * then holds the lock. The lock is tried and never waited for: a claim holds row locks already and takes more after
     * this, so two orchestrators that wait here could wait for each other. A claim that did not get it stays pending
     * for the next pass.
     */
    private boolean hasFree(Connection c, FactoryTurn turn) throws SQLException {
        // Counted before the lock too: with no gate no claim may miss its turn because another one holds the lock.
        if (!usage(c).isGated()) {
            return true;
        }
        try (PreparedStatement ps = c.prepareStatement(TRY_LOCK); ResultSet rs = ps.executeQuery()) {
            rs.next();
            if (!rs.getBoolean(1)) {
                return false;
            }
        }
        // The counts before the rows: a check whose row is made in between is then in the rows, or its build still in the counts.
        FactoryQueueView.Found now = new FactoryQueueView.Found(usage(c), FactoryQueueRows.pending(c));
        return now.usage().free() > 0 && turn.isStillFirst().test(now);
    }

    /** For a claim, inside its transaction, after every check that can refuse or defer the row without a slot. */
    void requireFree(Connection c, FactoryTurn turn) throws SQLException {
        if (!hasFree(c, turn)) {
            throw new NoFreeSlot();
        }
    }
}
