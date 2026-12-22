package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkPublicationPermit;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Claims a held build for its publication. The whole permit is judged under the build's lock before anything else is
 * touched, so a permit that is wrong, expired or revoked never ends a check.
 */
@ApplicationScoped
public class WorkPublicationClaims {
    /** PostgreSQL's code for a lock that was not free within {@code lock_timeout}. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    @Inject
    DataSource dataSource;

    @Inject
    WorkRunStore store;

    @Inject
    WorkspaceLeases leases;

    @Inject
    HeldBuildUsers users;

    /**
     * Ends the checks that are the only thing in the way and claims again, as long as the permit lives and for at most
     * {@link HeldBuildUsers#LIMIT}. The caller has already found the workspace on its daemon. Another daemon must never
     * take this claim.
     *
     * @return false when this permit publishes nothing
     */
    public boolean claim(RunCommand.PublishWorkRun request) {
        Duration life = Duration.between(Instant.now(), request.permit().expiresAt());
        WaitLimit wait = WaitLimit.of(life.compareTo(HeldBuildUsers.LIMIT) < 0 ? life : HeldBuildUsers.LIMIT);
        while (true) {
            HeldClaim claim = attempt(request, wait.left());
            if (claim.answer() != HeldClaim.Answer.BUSY) {
                return claim.isClaimed();
            }
            if (!users.end(request.runId(), claim.checks(), wait.left())) {
                return false;
            }
        }
    }

    /**
     * One claim: claimed, refused, or busy with the checks that must end first.
     *
     * @param lockWait how long each lock is waited for; a lock that is not free by then refuses the permit
     */
    HeldClaim attempt(RunCommand.PublishWorkRun request, Duration lockWait) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            HeldClaim claim = decidedOrRolledBack(c, request, lockWait);
            if (claim.isClaimed()) {
                c.commit();
            } else {
                c.rollback();
            }
            return claim;
        } catch (SQLException failure) {
            if (LOCK_NOT_AVAILABLE.equals(failure.getSQLState())) {
                return HeldClaim.REFUSED;
            }
            throw new IllegalStateException("A publication could not be claimed", failure);
        }
    }

    private HeldClaim decidedOrRolledBack(Connection c, RunCommand.PublishWorkRun request, Duration lockWait)
            throws SQLException {
        try {
            HeldBuildRows.limitLockWaits(c, lockWait);
            HeldBuildRows.lock(c, request.runId());
            return decided(c, request);
        } catch (SQLException failure) {
            c.rollback();
            throw failure;
        }
    }

    private HeldClaim decided(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        Optional<WorkRunStore.Held> held = locked(c, request.runId());
        if (held.isEmpty() || !isFor(held.orElseThrow(), request.permit()) || !isAllowedNow(c, request)
                || HeldBuildRows.hasSuccessor(c, request.runId())) {
            return HeldClaim.REFUSED;
        }
        List<UUID> checks = HeldBuildRows.owedChecks(c, request.runId());
        if (!checks.isEmpty()) {
            return HeldClaim.busy(checks);
        }
        publishing(c, request);
        lease(c, held.orElseThrow());
        return HeldClaim.claimed(List.of());
    }

    private Optional<WorkRunStore.Held> locked(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM runworker.work_run WHERE run_id=? FOR UPDATE")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(store.read(row)) : Optional.empty();
            }
        }
    }

    private static boolean isFor(WorkRunStore.Held held, WorkPublicationPermit permit) {
        return "ready".equals(held.state()) && held.ready() != null
                && held.execution().work().equals(permit.work())
                && held.ready().head().equals(permit.head());
    }

    /**
     * No cancel, no revocation, and the permit lives. Read after the locks, by the clock and not by {@code now()}, which
     * is when the transaction began: a permit can expire while its claim waits for a lock.
     */
    private static boolean isAllowedNow(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT clock_timestamp(),
                    EXISTS (SELECT 1 FROM runworker.run_claim WHERE run_id=? AND slot='cancel')
                    OR EXISTS (SELECT 1 FROM runworker.work_publication_revocation WHERE run_id=? AND binding=?)
                """)) {
            ps.setString(1, request.runId());
            ps.setString(2, request.runId());
            ps.setString(3, request.permit().work().publicationKey());
            try (ResultSet row = ps.executeQuery()) {
                return row.next() && !row.getBoolean(2) && request.permit().validAt(row.getTimestamp(1).toInstant());
            }
        }
    }

    private void publishing(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET state='publishing',permit=?,permit_id=?,updated_at=now() WHERE run_id=?
                """)) {
            ps.setBytes(1, store.encode(request.runId(), "permit", request));
            ps.setObject(2, request.permit().deliveryAttemptId());
            ps.setString(3, request.runId());
            ps.executeUpdate();
        }
    }

    private void lease(Connection c, WorkRunStore.Held held) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at,unit_id)
                VALUES (?,?,now(),?) ON CONFLICT(run_id) DO UPDATE
                SET owner_id=EXCLUDED.owner_id,heartbeat_at=now(),unit_id=EXCLUDED.unit_id,preserved_at=NULL
                """)) {
            ps.setString(1, held.execution().runId());
            ps.setString(2, leases.ownerId());
            ps.setString(3, held.unitId());
            ps.executeUpdate();
        }
    }
}
