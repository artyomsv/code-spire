package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * One user at a time for a held build's kept work (artyomsv/code-spire#667). A check reads it, a retry or a later plan
 * step starts from it, a publication pushes it, and a retired build's removal deletes it. The claims decide who may use
 * it ({@link HeldBuildRows}); this class ends the checks that are in the way of whoever was let in.
 *
 * <p>A limit here is when a wait gives up, and no wait succeeds after it. It does not interrupt a removal that has
 * started: on Kubernetes one removal may take a minute, so the caller can get its answer that much later.
 *
 * <p>The check may run in another worker, so everything here is read from its row and written to it. This class never ends
 * a row, also when its owner is dead: only the thread of the check does, or a worker that took the check over
 * ({@link WorkVerifyStore#takeOver}).
 */
@ApplicationScoped
public class HeldBuildUsers {
    private static final Logger LOG = Logger.getLogger(HeldBuildUsers.class);

    /** The detail of a build that started nothing, because the build it starts from has another user. */
    static final String IN_USE = "held_build_in_use";

    /** More than the minute that one removal may take on Kubernetes. */
    static final Duration LIMIT = Duration.ofMinutes(3);

    /** The most that a wait can take: a removal that began just before the limit is not interrupted. */
    static final Duration LONGEST_WAIT = LIMIT.plus(Duration.ofMinutes(1));

    private static final int STATEMENT_TIMEOUT_SECONDS = 5;

    /** Two parameters: the attempts, and the seconds after which the owner of a check is silent. */
    private static final String ONE_IS_ALIVE = "SELECT 1 FROM runworker.work_verify WHERE attempt_id=ANY(?) AND state='running'"
            + " AND NOT (" + HeldBuildRows.OWNER_IS_SILENT + ")";

    @Inject
    DataSource dataSource;

    @Inject
    RunRuntime runtime;

    @Inject
    RunRegistry registry;

    @Inject
    RunHost host;

    @ConfigProperty(name = "spire.run.orphan-stale-after-seconds")
    long staleAfterSeconds;

    /** Between two looks at a check that is being ended. */
    Duration pause = Duration.ofSeconds(1);

    /** The result of a build that started nothing, because the build it starts from has another user. */
    static RunResult.RunFailed inUse(String runId) {
        RunFailureCause cause = RunFailureCause.RUNTIME_UNAVAILABLE;
        return new RunResult.RunFailed(runId, cause.name(), IN_USE, cause.isRetryable(), null, List.of());
    }

    /**
     * Ends every check of a held build that its owner has already closed to new checks: a retired build is not
     * {@code ready}, so no check can claim it after this read.
     *
     * @return as {@link #end}
     */
    boolean endChecks(String heldRunId, Duration limit) {
        WaitLimit wait = WaitLimit.of(limit);
        List<UUID> attempts;
        try (Connection c = dataSource.getConnection()) {
            attempts = HeldBuildRows.owedChecks(c, host, heldRunId);
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
        return end(heldRunId, attempts, wait.left());
    }

    /**
     * Ends the checks that a claim found under the lock. A list read later could miss one whose own removal failed, or
     * hold the claimant itself.
     *
     * @return false when one of them still runs, or may still have something in the runtime, when {@code limit} is over;
     *         also when the worker stops, because the next worker ends what is left
     */
    boolean end(String heldRunId, List<UUID> attempts, Duration limit) {
        if (!(runtime instanceof PublicationRuntime publication)) {
            return true; // It holds no build, so it runs no check.
        }
        WaitLimit wait = WaitLimit.of(limit);
        for (UUID attempt : attempts) {
            if (!end(publication, new Check(heldRunId, attempt), wait)) {
                LOG.warnf("the check %s of held build %s did not end in time; the build's kept work stays with it",
                        attempt, heldRunId);
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a living worker runs a check of this unit on this host, whatever name of the host its row has. Asked before all of
     * a unit is removed: a worker that replaces one under a new name does not find that check by its rows.
     */
    boolean isCheckedHere(PublicationRuntime publication, RunHandle unit) {
        List<UUID> here = publication.verifiesHere(unit);
        if (here.isEmpty()) {
            return false;
        }
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(ONE_IS_ALIVE)) {
            ps.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            ps.setArray(1, c.createArrayOf("uuid", here.toArray()));
            ps.setDouble(2, staleAfterSeconds);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
    }

    private record Check(String runId, UUID attempt) {}

    private enum State { RUNNING, OWES_A_REMOVAL, CLEANED }

    /**
     * Removes the check until a removal succeeds that began after its row said it was over. Its objects alone prove
     * nothing: the row is committed before the first one exists, so a check with nothing to remove may still be about to
     * make it. The row leaves {@code running} only when the check's own thread has finished with the runtime, or when
     * recovery ended a check whose owner is dead. A stop leaves that row {@code running}, so the loop looks for one
     * itself, on both sides of a removal: an interrupted one records nothing.
     */
    private boolean end(PublicationRuntime publication, Check check, WaitLimit wait) {
        while (!wait.isOver()) {
            State before = stateOf(check.attempt());
            if (wait.isOver() || registry.isStopping()) {
                return false; // The look took the last of the time, and whoever waits may not use the build any more.
            }
            if (before == State.CLEANED) {
                return true;
            }
            if (before == State.RUNNING) {
                beginsToRemove(check.attempt()); // Before the removal: the check's own thread may see its end at once.
            }
            boolean isRemoved = removed(publication, check);
            if (registry.isStopping()) {
                return false;
            }
            if (isRemoved && before == State.OWES_A_REMOVAL) {
                cleaned(check.attempt());
                return !wait.isOver();
            }
            if (!wait.pause(pause)) {
                return false;
            }
        }
        return false;
    }

    /**
     * Whether a removal of this check began while it ran, for the next user of its build. It may have killed the check
     * or found nothing yet, so only an exit code of a kill may be blamed on it.
     */
    boolean hasBegunToRemove(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_verify WHERE attempt_id=? AND removal_began_at IS NOT NULL")) {
            ps.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            ps.setObject(1, attempt);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
    }

    /** Nothing is removed when this cannot be written: the check would call its kill a failure of the code. */
    private void beginsToRemove(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_verify SET removal_began_at=now()
                WHERE attempt_id=? AND state='running' AND removal_began_at IS NULL
                """)) {
            ps.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            ps.setObject(1, attempt);
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The removal of a check could not be recorded", failure);
        }
    }

    /** A removal can fail because the check's own thread removes the same objects, so a failure is tried again. */
    private static boolean removed(PublicationRuntime publication, Check check) {
        try {
            publication.removeVerify(new RunHandle(check.runId(), check.runId()), check.attempt());
            return true;
        } catch (RuntimeException kept) {
            // Class only: a message can quote the unit's decrypted environment.
            LOG.debugf("the check %s of held build %s was not removed (%s)", check.attempt(), check.runId(),
                    kept.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Records that nothing of a finished check is left. Called only after a removal that succeeded, or for a check that
     * made nothing. A failed write leaves the removal owed, and the next user of the build removes nothing once more. So
     * does a check of another host, or one that names no host of a build that another runtime arm holds: this worker cannot
     * see its objects, and finding none proves nothing.
     */
    void cleaned(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_verify v SET cleaned_at=now()
                WHERE v.attempt_id=? AND v.state='finished' AND v.cleaned_at IS NULL
                    AND COALESCE(v.ran_on=?,NOT EXISTS (
                        SELECT 1 FROM runworker.work_run r WHERE r.run_id=v.run_id AND r.held_by<>?))
                """)) {
            ps.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            ps.setObject(1, attempt);
            ps.setString(2, host.id());
            ps.setString(3, runtime.type().name());
            ps.executeUpdate();
        } catch (SQLException unrecorded) {
            LOG.warnf("the check %s was removed and that was not recorded (%s); its removal stays owed", attempt,
                    unrecorded.getSQLState());
        }
    }

    private State stateOf(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT state FROM runworker.work_verify WHERE attempt_id=? AND cleaned_at IS NULL")) {
            ps.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            ps.setObject(1, attempt);
            return read(ps);
        } catch (SQLException failure) {
            throw unreadable(failure);
        }
    }

    private static State read(PreparedStatement owed) throws SQLException {
        try (ResultSet row = owed.executeQuery()) {
            if (!row.next()) {
                return State.CLEANED;
            }
            return "running".equals(row.getString(1)) ? State.RUNNING : State.OWES_A_REMOVAL;
        }
    }

    private static IllegalStateException unreadable(SQLException failure) {
        return new IllegalStateException("The checks of a held build could not be read", failure);
    }
}
