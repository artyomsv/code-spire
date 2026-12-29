package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkPublicationPermit;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Claims a held build for its publication. The whole permit is judged under the build's lock before anything else is
 * touched, so a permit that is wrong, expired or revoked never ends a check.
 */
@ApplicationScoped
public class WorkPublicationClaims {
    private static final Logger LOG = Logger.getLogger(WorkPublicationClaims.class);

    /** PostgreSQL's code for a lock that was not free within {@code lock_timeout}. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    /**
     * No cancel, no revocation, and the permit lives, by the clock and not by {@code now()}, which is when the
     * transaction began: a permit can expire while its claim waits for a lock. One that this worker did not take
     * ({@link DeclinedPermits}) stays refused, because the orchestrator takes it back.
     */
    private static final String ALLOWED_NOW = """
            clock_timestamp() >= ? AND clock_timestamp() < ?
            AND NOT EXISTS (SELECT 1 FROM runworker.run_claim WHERE run_id=? AND slot='cancel')
            AND NOT EXISTS (SELECT 1 FROM runworker.work_publication_revocation WHERE run_id=? AND binding=?)
            AND NOT EXISTS (SELECT 1 FROM runworker.work_publication_declined WHERE attempt_id=? AND issued_at=?)
            """;

    @Inject
    DataSource dataSource;

    @Inject
    WorkRunStore store;

    @Inject
    WorkspaceLeases leases;

    @Inject
    HeldBuildUsers users;

    @Inject
    RunHost host;

    /** The database did not answer the commit of a claim, so the claim may be in the row. It found the build ready under its lock. */
    static final class Unanswered extends IllegalStateException {
        Unanswered(SQLException lost) {
            super("Whether a publication was claimed is not known", lost);
        }
    }

    /**
     * Ends the checks that are the only thing in the way and claims again, as long as the permit lives and for at most
     * {@link HeldBuildUsers#LIMIT}. The caller has already found the workspace on its daemon. Another daemon must never
     * take this claim.
     *
     * @return false when this permit publishes nothing
     */
    public boolean claim(RunCommand.PublishWorkRun request) {
        return claim(request, request.permit().expiresAt(), BooleanSupplier::getAsBoolean);
    }

    /**
     * The same for a permit that may be good for less than its life. It has no turn while a check ends.
     *
     * @param tries no claim is committed after {@link PermitTries#claimableUntil}, whatever it waited for
     */
    boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
        boolean isOwn = false;
        try {
            isOwn = claim(request, tries.claimableUntil(), tries::withoutTurn);
            return isOwn;
        } catch (Unanswered lost) {
            isOwn = true;
            throw lost;
        } finally {
            tries.ownsTheClaim(isOwn);
        }
    }

    /** @param ends makes the wait for the checks, and says whether the claim goes on */
    private boolean claim(RunCommand.PublishWorkRun request, Instant before, Predicate<BooleanSupplier> ends) {
        Duration life = Duration.between(Instant.now(), before);
        WaitLimit wait = WaitLimit.of(life.compareTo(HeldBuildUsers.LIMIT) < 0 ? life : HeldBuildUsers.LIMIT);
        while (true) {
            HeldClaim claim = attempt(request, wait);
            if (claim.answer() != HeldClaim.Answer.BUSY) {
                return claim.isClaimed();
            }
            if (!ends.test(() -> users.end(request.runId(), claim.checks(), wait.left()))) {
                return false;
            }
        }
    }

    /** Every worker gets each permit, so with several of them all but one are refused each time: that is no warning. */
    void logRefusal(RunCommand.PublishWorkRun request) {
        if (isInUse(request)) {
            LOG.infof("run %s: this publication permit is already claimed, by another worker or by an earlier copy of it",
                    request.runId());
            return;
        }
        LOG.warnf("run %s: publication permit was not claimed; binding, head, state, time, cancellation, another build or a"
                + " running check did not permit it", request.runId());
    }

    /** A failed read is a no: it is only for the log, and must not cost the answer that the caller still sends. */
    private boolean isInUse(RunCommand.PublishWorkRun request) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM runworker.work_run
                WHERE run_id=? AND permit_id=? AND permit_issued_at=? AND state<>'ready'
                """)) {
            ps.setString(1, request.runId());
            ps.setObject(2, request.permit().deliveryAttemptId());
            ps.setTimestamp(3, Timestamp.from(request.permit().issuedAt()));
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException unread) {
            return false;
        }
    }

    /**
     * One claim: claimed, refused, or busy with the checks that must end first.
     *
     * @param wait the time of the whole claim, every lock included; when it is over the permit is refused
     */
    HeldClaim attempt(RunCommand.PublishWorkRun request, WaitLimit wait) {
        boolean isCommitting = false;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            HeldClaim claim = decidedOrRolledBack(c, request, wait);
            if (!claim.isClaimed()) {
                c.rollback();
                return claim;
            }
            if (wait.isOver()) {
                c.rollback();
                return HeldClaim.REFUSED;
            }
            isCommitting = true;
            c.commit();
            return claim;
        } catch (SQLException failure) {
            if (isCommitting) {
                throw new Unanswered(failure);
            }
            if (LOCK_NOT_AVAILABLE.equals(failure.getSQLState())) {
                return HeldClaim.REFUSED;
            }
            throw new IllegalStateException("A publication could not be claimed", failure);
        }
    }

    private HeldClaim decidedOrRolledBack(Connection c, RunCommand.PublishWorkRun request, WaitLimit wait)
            throws SQLException {
        try {
            HeldBuildLocks.takeWithin(c, HeldBuildLocks.forUse(host, request.runId()), wait);
            HeldBuildRows.limitLockWaits(c, wait.left()); // The row can be locked too.
            return decided(c, request, wait);
        } catch (SQLException failure) {
            c.rollback();
            throw failure;
        }
    }

    private HeldClaim decided(Connection c, RunCommand.PublishWorkRun request, WaitLimit wait) throws SQLException {
        var held = locked(c, request.runId());
        if (held.isEmpty() || !isFor(held.orElseThrow().build(), request.permit()) || !isAllowedNow(c, request)
                || HeldBuildRows.hasSuccessor(c, request.runId())) {
            return HeldClaim.REFUSED;
        }
        List<UUID> checks = HeldBuildRows.owedChecks(c, host, request.runId());
        if (!checks.isEmpty()) {
            return HeldClaim.busy(checks);
        }
        if (wait.isOver() || !publishing(c, request, held.orElseThrow().publisherId())) {
            return HeldClaim.REFUSED;
        }
        GuestRows.expect(c, host, request.runId());
        // The lease's row may be locked too, and this claim keeps two locks while it waits.
        HeldBuildRows.limitLockWaits(c, wait.left());
        lease(c, held.orElseThrow().build());
        return HeldClaim.claimed(List.of());
    }

    /** Replaying an expired command can only close the exact ready or spent predecessor.
     * The lock and database clock exclude a claimant that arrived before the deadline. */
    boolean expireUnclaimed(RunCommand.PublishWorkRun request) {
        var permit = request.permit();
        if (!permit.reviewFix()) return false;
        try (var c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            HeldBuildRows.lock(c, request.runId());
            var held = locked(c, request.runId()).filter(row -> isFor(row.build(), permit));
            if (held.isEmpty() || HeldBuildRows.hasSuccessor(c, request.runId())) {
                c.rollback();
                return false;
            }
            var row = held.orElseThrow().build();
            var result = new dev.codespire.contract.event.RunResult.RunFailed(request.runId(), "GATE_REFUSED",
                    "The publication permit expired before worker acceptance", false, row.ready().tokenUsage(),
                    List.of()).withPayer(row.execution().execution().payer()).unpublished(permit.deliveryAttemptId());
            boolean closed = expire(c, request, held.orElseThrow().publisherId(), store.encode(request.runId(), "final", result));
            c.commit();
            return closed;
        } catch (SQLException failure) { throw new IllegalStateException("Cannot reconcile publication expiry", failure); }
    }

    /** LeftPermits.forget clears the publisher ID on a ready row. The encrypted permit still fences renewals. */
    private record Locked(WorkRunStore.Held build, UUID publisherId) {}

    private boolean expire(Connection c, RunCommand.PublishWorkRun request, UUID previous, byte[] result) throws SQLException {
        try (var ps = c.prepareStatement("""
                UPDATE runworker.work_run SET state='finished',final_result=?,release_pending=true,updated_at=now()
                WHERE run_id=? AND permit_id IS NOT DISTINCT FROM ? AND clock_timestamp() >= ?
                  AND NOT checkpoint_lost AND final_result IS NULL
                  AND NOT EXISTS (SELECT 1 FROM runworker.work_publication_declined WHERE attempt_id=? AND issued_at=?)
                  AND NOT EXISTS (SELECT 1 FROM runworker.run_claim WHERE run_id=? AND slot='cancel')
                  AND NOT EXISTS (SELECT 1 FROM runworker.work_publication_revocation WHERE run_id=? AND binding=?)
                """)) {
            ps.setBytes(1, result);
            ps.setString(2, request.runId());
            ps.setObject(3, previous);
            ps.setTimestamp(4, Timestamp.from(request.permit().expiresAt()));
            ps.setObject(5, request.permit().deliveryAttemptId());
            ps.setTimestamp(6, Timestamp.from(request.permit().issuedAt()));
            ps.setString(7, request.runId());
            ps.setString(8, request.runId());
            ps.setString(9, request.permit().work().publicationKey());
            return ps.executeUpdate() == 1;
        }
    }

    private Optional<Locked> locked(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM runworker.work_run WHERE run_id=? FOR UPDATE")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                if (!row.next()) return Optional.empty();
                var build = store.read(row);
                UUID publisherId = row.getObject("permit_id", UUID.class);
                UUID attempt = build.permit() == null ? null : build.permit().permit().deliveryAttemptId();
                if (!java.util.Objects.equals(publisherId, attempt)
                        && !(publisherId == null && "ready".equals(build.state()))) return Optional.empty();
                return Optional.of(new Locked(build, publisherId));
            }
        }
    }

    private static boolean isFor(WorkRunStore.Held held, WorkPublicationPermit permit) {
        if (held.ready() == null || !held.execution().work().equals(permit.work())
                || !held.ready().head().equals(permit.head())) return false;
        if ("ready".equals(held.state())) {
            if (held.permit() == null) return permit.parkedAttemptId() == null;
            // A publisher that returned its permit before a write keeps that permit on the ready row.
            var returned = held.permit().permit();
            return !returned.reviewFix() && !permit.reviewFix()
                    // Older repairs carried the branch lease but no reviewFix flag.
                    || permit.reviewFix() && returned.work().equals(permit.work()) && returned.head().equals(permit.head())
                    && returned.deliveryAttemptId().equals(permit.deliveryAttemptId())
                    && returned.issuedAt().isBefore(permit.issuedAt())
                    && java.util.Objects.equals(returned.parkedAttemptId(), permit.parkedAttemptId())
                    && permit.expectedRemoteHead().equals(returned.expectedRemoteHead())
                    && java.util.Objects.equals(returned.mergedBaseTip(), permit.mergedBaseTip());
        }
        if (permit.parkedAttemptId() == null) return false;
        if (!"parked".equals(held.state()) || held.permit() == null || !held.parkedChecked()) return false;
        var spent = held.permit().permit();
        return spent.reviewFix() && permit.parkedAttemptId().equals(spent.deliveryAttemptId())
                && spent.work().equals(permit.work()) && spent.head().equals(permit.head())
                && spent.expectedRemoteHead().equals(permit.expectedRemoteHead())
                && java.util.Objects.equals(spent.mergedBaseTip(), permit.mergedBaseTip());
    }

    /** Asked after the locks and before a check is named: a permit that is not good must end none. */
    boolean isAllowedNow(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 WHERE " + ALLOWED_NOW)) {
            bindAllowedNow(ps, 1, request);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private static void bindAllowedNow(PreparedStatement ps, int first, RunCommand.PublishWorkRun request)
            throws SQLException {
        ps.setTimestamp(first, Timestamp.from(request.permit().issuedAt()));
        ps.setTimestamp(first + 1, Timestamp.from(request.permit().expiresAt()));
        ps.setString(first + 2, request.runId());
        ps.setString(first + 3, request.runId());
        ps.setString(first + 4, request.permit().work().publicationKey());
        ps.setObject(first + 5, request.permit().deliveryAttemptId());
        ps.setTimestamp(first + 6, Timestamp.from(request.permit().issuedAt()));
    }

    /** @return false when the permit ended, or was cancelled or revoked, since {@link #isAllowedNow} was asked */
    private boolean publishing(Connection c, RunCommand.PublishWorkRun request, UUID previous) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET state='publishing',permit=?,permit_id=?,permit_issued_at=?,published_on=?,
                    publish_from=NULL,publisher_started_at=NULL,updated_at=now(),
                    parked_result=NULL, parked_sent_at=NULL, parked_checked_at=NULL
                WHERE run_id=? AND permit_id IS NOT DISTINCT FROM ? AND NOT checkpoint_lost
                  AND state IN ('ready','parked') AND final_result IS NULL AND
                """ + ALLOWED_NOW)) {
            ps.setBytes(1, store.encode(request.runId(), "permit", request.withStore(null)));
            ps.setObject(2, request.permit().deliveryAttemptId());
            ps.setTimestamp(3, Timestamp.from(request.permit().issuedAt()));
            ps.setString(4, host.id());
            ps.setString(5, request.runId());
            ps.setObject(6, previous);
            bindAllowedNow(ps, 7, request);
            return ps.executeUpdate() == 1;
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
