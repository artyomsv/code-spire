package dev.codespire.orchestrator.work;

import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.FactoryConfig;
import dev.codespire.orchestrator.factory.RunTarget;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * How many factory runs the run workers can take, and which worker has a free slot. {@link SlotCount} has the rule for whose
 * slot a command takes. A specification, a plan, a build, a {@code /fix} and a check each hold one slot; a review never does.
 *
 * <p>Every slot comes back. A run gives its slot back when its status changes, or after {@link #holdLimit} when no
 * status ever comes and no worker lists it (an orchestrator that died between the claim and the send leaves the run
 * {@code queued}). A check gives it back when it is answered, and {@link WorkVerifyDeadline} answers for a silent one.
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

    /** The runs that a worker may still have. {@code awaiting_delivery} is not one: see {@link SlotRows}. */
    static final String OPEN_RUN = "r.kind NOT IN ('REVIEW','RECONCILE','FOLLOWUP')"
            + " AND r.status IN ('queued','running','dispatch_uncertain')";

    /** One bind: the hold limit in seconds. */
    static final String SLOT_ENDS_AT = "COALESCE(r.agent_started_at, r.started_at) + make_interval(secs => ?)";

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
     * @param capacity     the slots of every worker that takes factory work now
     * @param inUse        the slots taken on those workers, with {@code unplaced}
     * @param unplaced     the commands that count against the total: no worker at work has them, or they are finished builds
     * @param byRepository the open commands of each repository, one on a worker that takes no more work included. For the fair
     *                     order only
     * @param now          the database's clock
     * @param workers      what each worker that takes factory work has
     * @param hosts        the hosts of the workers that take builds, one that has no partition now included. A worker that does
     *                     not name its host is not in it
     * @param wanted       the places of the waiting rows that only some of those hosts can read. For {@link #target} only
     */
    public record Usage(boolean isGated, long capacity, int inUse, long unplaced, Map<UUID, Integer> byRepository, Instant now,
                        List<WorkerLoad> workers, Set<String> hosts, Set<String> wanted) {

        /** The totals alone, with no worker known by name. */
        Usage(boolean isGated, long capacity, int inUse, Map<UUID, Integer> byRepository, Instant now) {
            this(isGated, capacity, inUse, inUse, byRepository, now, List.of(), Set.of(), Set.of());
        }

        /** The same counts, for a choice that leaves room for these rows where it can. */
        Usage besides(List<FactoryOrder.Pending> waiting) {
            Set<String> places = waiting.stream().map(FactoryOrder.Pending::place).filter(place -> !isReadByAll(place))
                    .collect(Collectors.toUnmodifiableSet());
            return new Usage(isGated, capacity, inUse, unplaced, byRepository, now, workers, hosts, places);
        }

        /** The free slots; without a gate there is always one. A worker with too many runs takes nothing from the others. */
        public long free() {
            if (!isGated) {
                return Long.MAX_VALUE;
            }
            return Math.max(0, workers.isEmpty() ? capacity - inUse
                    : workers.stream().mapToLong(WorkerLoad::free).sum() - unplaced);
        }

        /** The free slots for work that goes on from a build of this place. Never more than {@link #free()}. */
        public long free(String place) {
            if (!isGated || workers.isEmpty()) {
                return free();
            }
            return Math.min(free(), readers(place).mapToLong(WorkerLoad::free).sum());
        }

        /** Workers take factory work now, and none of them can read a build of this place: its host is away, not full. */
        boolean isAway(String place) {
            return !workers.isEmpty() && readers(place).findAny().isEmpty();
        }

        private Stream<WorkerLoad> readers(String place) {
            return workers.stream().filter(worker -> HostPlace.admits(place, worker.host()));
        }

        /** Whether it does not matter to which worker a command for a build of this place goes. */
        boolean isReadByAll(String place) {
            return SlotCount.isReadByAll(hosts, place);
        }

        /** {@link #target(String, String)} for a command that starts from no other build. */
        RunTarget target(String commandId) {
            return target(null, commandId);
        }

        /**
         * Where a command goes: to the worker with the most room, then the first by id, of those that can read a build of this
         * place. One with a free slot goes first: a slot that is kept for a check is not free. Of those, one goes first that no
         * other waiting row needs which can go to fewer hosts. With no slot free it is the least loaded one, for the runs that do
         * not wait. By its key when that worker does not say which partitions it reads.
         */
        RunTarget target(String place, String commandId) {
            return choice(place).map(worker -> worker.target(commandId)).orElse(RunTarget.BY_KEY);
        }

        private Optional<WorkerLoad> choice(String place) {
            return readers(place).max(Comparator.<WorkerLoad, Boolean>comparing(worker -> worker.free() > 0)
                    .thenComparing(worker -> worker.free() == 0 || !isWanted(worker, place))
                    .thenComparing(WorkerLoad.MOST_ROOM));
        }

        /**
         * The counts after a command for a build of this place was sent, as the next claim will count it: on the worker that
         * {@link #target} chooses. One that goes by its key has no worker yet, and counts against the total.
         */
        Usage afterOneFor(String place) {
            Optional<WorkerLoad> chosen = choice(place).filter(worker -> !worker.partitions().isEmpty());
            List<WorkerLoad> after = workers.stream().map(worker -> chosen.filter(worker::equals).isPresent() ? worker.withOneMore() : worker)
                    .toList();
            return new Usage(isGated, capacity, inUse + 1, chosen.isPresent() ? unplaced : unplaced + 1, byRepository, now, after, hosts, wanted);
        }

        private boolean isWanted(WorkerLoad worker, String byPlace) {
            return wanted.stream().anyMatch(place -> !place.equals(byPlace) && HostPlace.admits(place, worker.host()));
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
                    + " works, on a run worker that went silent or does not report its runs, gives its slot back, and more runs are"
                    + " sent than the run workers can take.",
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
        return usage(c, KnownPartitions.UNKNOWN);
    }

    /** The slots for a command that is given a place: a worker whose partitions the topic does not have any more gives none. */
    private Usage usage(Connection c, KnownPartitions known) throws SQLException {
        return SlotCount.of(SlotRows.workers(c).within(known), SlotRows.open(c, holdLimit), SlotRows.now(c));
    }

    /** The open runs that take no slot because of {@link #holdLimit}, by the same rule as {@link #usage(Connection)}. */
    Set<String> pastTheLimit(Connection c) throws SQLException {
        return SlotCount.pastTheLimit(SlotRows.workers(c), SlotRows.open(c, holdLimit), SlotRows.now(c));
    }

    /** Where a run goes that does not wait for a slot ({@link RunPlacement}). */
    RunTarget leastLoaded(Connection c, String runId, KnownPartitions known) throws SQLException {
        return known.target(usage(c, known).besides(FactoryQueueRows.pending(c)), runId);
    }

    /**
     * The slots, when the claim on {@code c} may take one for its row now. The answer is good until that transaction ends,
     * because it then holds the lock. The lock is tried and never waited for: a claim holds row locks already and takes more after
     * this, so two orchestrators that wait here could wait for each other. A claim that did not get it stays pending
     * for the next pass. {@link RunPlacement} holds the lock for a moment too.
     */
    private Optional<Usage> withFree(Connection c, FactoryTurn turn, KnownPartitions known) throws SQLException {
        // Counted before the lock too: with no gate no claim may miss its turn because another one holds the lock.
        Usage before = usage(c, known);
        if (!before.isGated()) {
            return Optional.of(before);
        }
        if (!takesTheQueue(c)) {
            return Optional.empty();
        }
        // The counts before the rows: a check whose row is made in between is then in the rows, or its build still in the counts.
        FactoryQueueView.Found now = new FactoryQueueView.Found(usage(c, known), FactoryQueueRows.pending(c));
        if (now.usage().free() == 0) {
            return Optional.empty();
        }
        if (now.usage().free(turn.place()) == 0) {
            throw new NoRoomOnItsHost();
        }
        return turn.isStillFirst().test(now) ? Optional.of(now.usage().besides(now.pending())) : Optional.empty();
    }

    /**
     * Tries the lock of the queue once, and does not wait.
     *
     * @return whether the transaction on {@code c} has it now, and keeps it to its end
     */
    boolean takesTheQueue(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(TRY_LOCK); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getBoolean(1);
        }
    }

    /**
     * For a claim, inside its transaction, after every check that can refuse or defer the row without a slot.
     *
     * @param known what {@link FactoryTurn#topic} said before the transaction
     * @return where the command goes. The claim writes it down, or the next claim would choose the same worker again
     * @throws NoFreeSlot      when no slot is free for this row now, and none for the rows behind it
     * @throws NoRoomOnItsHost when slots are free, and none on a host that can read the build of this row
     */
    RunTarget requireFree(Connection c, FactoryTurn turn, KnownPartitions known) throws SQLException {
        return known.target(withFree(c, turn, known).orElseThrow(NoFreeSlot::new), turn.place(), turn.attemptId().toString());
    }
}
