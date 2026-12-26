package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

/**
 * Work that needs a finished build of another host (artyomsv/code-spire#680). The orchestrator sends such work to a host that
 * can read the build, but the broker can give the partition to another worker meanwhile. This worker would find nothing, and
 * would call a build lost that is there. So it gives the work back before it claims, lists or starts anything.
 */
@ApplicationScoped
public class HeldElsewhere {

    private static final Logger LOG = Logger.getLogger(HeldElsewhere.class);

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    @Inject
    RunRuntime runtime;

    @Inject
    RunClaimStore claims;

    @Inject
    StoredBuilds stored;

    @Inject
    DeclinedPermits declined;

    @Inject
    RunResultReporter results;

    @Inject
    RunRegistry registry;

    @Inject
    WorkInHand hand;

    /** Between two tries to tell the orchestrator. Not final: a test does not wait. */
    Duration pause = Duration.ofSeconds(5);

    /**
     * @param store     that has the needed build, as the command brought it; null when it named none
     * @param expiresAt as {@link RunWorkHeldElsewhere#expiresAt}
     */
    private record Need(String runId, UUID attemptId, String heldRunId, SealedBuildStore store, Instant expiresAt) {
    }

    /** @param host null in the row of an older worker */
    private record Row(String arm, String host, boolean isStored, boolean isDropped, boolean isReady) {
    }

    /**
     * Gives a command back when it needs a build of another host. The command is acknowledged only after the broker has the
     * answer, and it is never refused to the broker: a dead-lettered command would leave its run waiting for ever.
     *
     * @return whether the command is not this worker's. Not acknowledged, it is the next worker's
     */
    boolean isGivenBack(Message<RunCommand> message, RunCommand command) {
        if (registry.isStopping()) {
            return false; // Each kind of work leaves its command to the next worker. A question to the store takes time that a stop has not.
        }
        Optional<RunWorkHeldElsewhere> answer = of(command);
        if (answer.isEmpty()) {
            return false;
        }
        if (registry.isStopping()) {
            return true; // The stop may have cut the question to the store, and the answer would then name too few hosts.
        }
        LOG.infof("run %s: it needs the build %s, which is on %s and not on %s; it is given back and nothing is started",
                command.runId(), answer.orElseThrow().heldRunId(), answer.orElseThrow().place(), host.id());
        if (isSent(answer.orElseThrow())) {
            RunExecution.ack(message);
        }
        return true;
    }

    /** Tries until the broker has it. @return false when the worker drains or stops first */
    private boolean isSent(RunWorkHeldElsewhere answer) {
        while (!results.report(answer)) {
            if (registry.isStopping() || hand.isDraining() || !StoredBuilds.isRested(pause)) {
                LOG.warnf("run %s: the broker did not take the answer; the command is left for the next worker", answer.runId());
                return false;
            }
        }
        return true;
    }

    /** What to answer to this command. Empty when this host can do it, or when some worker has begun it already. */
    Optional<RunWorkHeldElsewhere> of(RunCommand command) {
        if (command instanceof RunCommand.ExecuteWorkRun build && build.execution().startFromRunId() != null) {
            return unlessClaimed(RunDispatcher.EXECUTE_SLOT, new Need(build.runId(), build.work().buildAttemptId(),
                    build.execution().startFromRunId(), build.startStore(), null));
        }
        if (command instanceof RunCommand.VerifyWork check && !check.commands().isEmpty()) {
            return unlessClaimed(WorkVerifyStore.slot(check.attemptId()),
                    new Need(check.runId(), check.attemptId(), check.runId(), check.store(), check.expiresAt()));
        }
        return Optional.empty();
    }

    /**
     * A command that comes a second time while its work runs must not go back in the line. Nor must a cancelled one, which would
     * wait there for a slot only to be answered: every worker answers it, and none reads the build for that.
     */
    private Optional<RunWorkHeldElsewhere> unlessClaimed(String slot, Need need) {
        return claims.taken(need.runId(), slot) || claims.taken(need.runId(), RunDispatcher.CANCEL_SLOT) ? Optional.empty()
                : rowOf(need.heldRunId()).flatMap(row -> answer(need, row));
    }

    /**
     * A permit goes to every worker, so the host of the build gets it too. The first time this worker says where the build is,
     * and takes the permit back, or the orchestrator would not learn it. After that it leaves the permits of this build alone:
     * to decline each one would take it away from the host that can use it.
     *
     * @return whether this worker must not claim the permit
     * @throws IllegalStateException when the broker did not take the place. The caller tries again while the permit lives, and
     *                               gives it back when it gets late: else nobody would answer it when that host is away
     */
    boolean isLeftToItsHost(RunCommand.PublishWorkRun request) {
        Need need = new Need(request.runId(), request.permit().deliveryAttemptId(), request.runId(), request.store(), null);
        Optional<RunWorkHeldElsewhere> answer = rowOf(request.runId()).filter(Row::isReady).flatMap(row -> answer(need, row));
        if (answer.isEmpty()) {
            return false;
        }
        if (registry.isStopping()) {
            return true; // As in isGivenBack. The stop hands the permit back without a place.
        }
        if (isSaidBefore(request.runId())) {
            return true;
        }
        if (!results.report(answer.orElseThrow())) {
            if (registry.isStopping()) {
                return true;
            }
            throw new IllegalStateException("The broker did not take the place of a finished build");
        }
        if (declined.decline(request, RunWorkStoreUnavailable.HELD_ELSEWHERE)) {
            LOG.infof("run %s: only %s can publish it now; its permit is given back once", request.runId(),
                    answer.orElseThrow().place());
        }
        return true;
    }

    /**
     * The same for a permit that goes back unused, by a worker that is drained or stops, or after a fault. Once it is said
     * where the build is, only its own host takes a permit back: this one would take it from that host each time.
     *
     * @return whether another host still has the build on its disk, and that was said before
     */
    boolean isKnownElsewhere(String runId) {
        return rowOf(runId).filter(row -> !row.isDropped() && row.host() != null && !row.host().equals(host.id())
                && !isOnThisDisk(runId, row)).isPresent() && isSaidBefore(runId);
    }

    private Optional<RunWorkHeldElsewhere> answer(Need need, Row row) {
        if (isReadHere(need, row)) {
            return Optional.empty();
        }
        String place = row.host() == null ? HostPlace.anyOf(row.arm()) : row.host();
        return Optional.of(new RunWorkHeldElsewhere(need.runId(), need.attemptId(), need.heldRunId(), place, need.expiresAt()));
    }

    /**
     * On the disk of this host, or in a build store on an arm that reads it from any host. While the disk of the other host is
     * still there, an object that is gone, cut or not answered for is no lost build: that host reads its disk. After the drop
     * the object is the only copy, and then whoever reads it says what became of it.
     *
     * <p>A host with a new name has the builds of its old one. Only its runtime knows that, so it is asked before the store.
     */
    private boolean isReadHere(Need need, Row row) {
        if (!host.arm().equals(row.arm())) {
            return false;
        }
        if (row.host() == null || row.host().equals(host.id())) {
            return true;
        }
        boolean isReadFromAnyHost = row.isStored() && host.armOfDropped() != null;
        if (isReadFromAnyHost && row.isDropped() || isOnThisDisk(need.heldRunId(), row)) {
            return true;
        }
        if (!isReadFromAnyHost) {
            return false;
        }
        stored.learn(need.runId(), need.store()); // This worker may never have heard of the store.
        return stored.isWhole(need.heldRunId());
    }

    /** A runtime that does not answer has not said it, and must not dead-letter the command. The next command asks again. */
    private boolean isOnThisDisk(String heldRunId, Row row) {
        try {
            return runtime.discoverUnits().stream().filter(unit -> unit.runId().equals(heldRunId))
                    .anyMatch(unit -> HeldHosts.isMadeHere(runtime, unit, row.isStored()));
        } catch (RuntimeException unanswered) {
            LOG.warnf(WithoutText.of(unanswered), "run %s: the runtime did not say whether this build of %s is here", heldRunId,
                    row.host());
            return false;
        }
    }

    /** Empty for a build that nobody can use any more: that one is lost on every host. */
    private Optional<Row> rowOf(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT held_by,held_on,stored_at IS NOT NULL,handoff_dropped_at IS NOT NULL,state='ready'
                FROM runworker.work_run WHERE run_id=? AND released_at IS NULL AND NOT release_pending
                """)) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(new Row(row.getString(1), row.getString(2), row.getBoolean(3),
                        row.getBoolean(4), row.getBoolean(5))) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean isSaidBefore(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_publication_declined WHERE run_id=? AND cause=?")) {
            ps.setString(1, runId);
            ps.setString(2, RunWorkStoreUnavailable.HELD_ELSEWHERE);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private static IllegalStateException failed(SQLException failure) {
        return new IllegalStateException("The host of a finished build could not be read", failure);
    }
}
