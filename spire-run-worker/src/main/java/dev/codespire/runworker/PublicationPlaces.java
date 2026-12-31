package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Where the publisher of a permit reads its build, and whether it was started, for an arm that keeps no mark of its own. Both
 * are in the build's row, because a container that ended can be removed by anybody, and then only the row knows that it was.
 */
@ApplicationScoped
public class PublicationPlaces {

    /** Where a publisher reads the build. */
    enum Place { DISK, STORE }

    /**
     * What an earlier call decided for this permit.
     *
     * @param isStarted a publisher was started, or was about to be, so it may have pushed
     */
    record Chosen(Place from, boolean isStarted) {
    }

    /** Parameters: the result, those of {@link #bindPermit}, its host, and three times the time before which a worker is silent. */
    private static final String LOST = """
            UPDATE runworker.work_run SET state='finished',updated_at=now(),final_result=?
            WHERE run_id=? AND permit_id=? AND (permit_issued_at IS NULL OR permit_issued_at=?) AND published_on=?
                AND state='publishing' AND final_result IS NULL AND
            """ + HeldBuildRows.LONG_SILENT + " AND " + KnownHosts.PUBLISHING_HOST_IS_SILENT;

    private static final String LOST_UNSTARTED = LOST + " AND publisher_started_at IS NULL";

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    /**
     * Empty while nobody chose for this permit and nothing was started. A worker from before these columns wrote no time of the
     * permit, no place and no mark. It read the disk, and nobody knows whether it started a publisher.
     */
    Optional<Chosen> of(RunCommand.PublishWorkRun permit) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT COALESCE(publish_from,'DISK'),publisher_started_at IS NOT NULL OR permit_issued_at IS NULL
                FROM runworker.work_run WHERE run_id=? AND permit_id=?
                    AND (permit_issued_at IS NULL OR (permit_issued_at=? AND publish_from IS NOT NULL))
                """)) {
            bindPermit(ps, 1, permit);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(new Chosen(Place.valueOf(row.getString(1)), row.getBoolean(2)))
                        : Optional.empty();
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /**
     * The place for a build that is being published. The first answer is kept, and the choice is not asked for again.
     *
     * @throws IllegalStateException when the build is not being published
     */
    Place once(String runId, Supplier<Place> choice) {
        Optional<Place> known = chosen(runId);
        return known.isPresent() ? known.orElseThrow() : kept(runId, choice.get());
    }

    private Optional<Place> chosen(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT publish_from FROM runworker.work_run WHERE run_id=? AND state='publishing' AND publish_from IS NOT NULL")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(Place.valueOf(row.getString(1))) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private Place kept(String runId, Place wanted) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET publish_from=COALESCE(publish_from,?) WHERE run_id=? AND state='publishing'
                RETURNING publish_from
                """)) {
            ps.setString(1, wanted.name());
            ps.setString(2, runId);
            try (ResultSet row = ps.executeQuery()) {
                if (!row.next()) {
                    throw new IllegalStateException("The build is not being published any more");
                }
                return Place.valueOf(row.getString(1));
            }
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /**
     * Called when the publisher exists, and right before it is started. A build that no store has has no place yet: its
     * publisher reads the disk.
     *
     * @param mayStart asked when the row has the mark and before that is committed, because the row can be locked for long. When
     *                 it says no, the mark does not stay
     * @return false when this permit does not publish the build any more, or may not start; then nothing may be started
     */
    boolean starts(RunCommand.PublishWorkRun permit, BooleanSupplier mayStart) {
        try {
            return BuildTransaction.committed(dataSource, c -> isMarked(c, permit) && mayStart.getAsBoolean());
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private static boolean isMarked(Connection c, RunCommand.PublishWorkRun permit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run
                SET publisher_started_at=COALESCE(publisher_started_at,now()),publish_from=COALESCE(publish_from,'DISK')
                WHERE run_id=? AND permit_id=? AND (permit_issued_at IS NULL OR permit_issued_at=?) AND state='publishing'
                """)) {
            bindPermit(ps, 1, permit);
            return ps.executeUpdate() == 1;
        }
    }

    /** A fresh claimant reporting failure before creation. Recovery takes the lease under the same lock. */
    boolean endsOwnedUnstarted(RunCommand.PublishWorkRun permit, byte[] result, String owner) {
        try {
            return BuildTransaction.underTheLock(dataSource, permit.runId(), c -> {
                try (PreparedStatement ps = c.prepareStatement("""
                        UPDATE runworker.work_run SET final_result=?,state='finished',release_pending=false,updated_at=now()
                        WHERE run_id=? AND permit_id=? AND permit_issued_at=? AND published_on=?
                          AND state='publishing' AND final_result IS NULL AND publisher_started_at IS NULL
                          AND EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?)
                        """)) {
                    ps.setBytes(1, result);
                    bindPermit(ps, 2, permit);
                    ps.setString(5, host.id());
                    ps.setString(6, owner);
                    return ps.executeUpdate() == 1;
                }
            });
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /**
     * Ends the publication of this permit when no publisher of it was started and no worker has it in hand. After it,
     * {@link #starts} answers no. A row of a worker from before the mark is left: nobody knows whether that one started. So is
     * one that got another host since it was listed: that host may have the build, and can give the permit back.
     *
     * @param result the terminal result, encrypted for the row
     */
    boolean endsUnstarted(RunCommand.PublishWorkRun permit, byte[] result, Instant staleBefore) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET state='finished',updated_at=now(),final_result=?
                WHERE run_id=? AND permit_id=? AND permit_issued_at=? AND state='publishing' AND final_result IS NULL
                    AND publisher_started_at IS NULL AND
                """ + UnfinishedRows.IS_LEFT_TO_THIS_HOST)) {
            ps.setBytes(1, result);
            bindPermit(ps, 2, permit);
            ps.setTimestamp(5, Timestamp.from(staleBefore));
            int next = UnfinishedRows.nameTheHost(ps, 6, host);
            ps.setTimestamp(next, Timestamp.from(staleBefore));
            ps.setTimestamp(next + 1, Timestamp.from(staleBefore));
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /**
     * Ends the publication of this permit whose publisher may have pushed and is not here. The host is asked for once more: the
     * row can have got another one since the recovery took it over, and that host can still read the publisher.
     *
     * @param result the terminal result, encrypted for the row
     * @return false when it is left to another host, or is over
     */
    boolean endsUnseen(RunCommand.PublishWorkRun permit, byte[] result, Instant staleBefore) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET state='finished',updated_at=now(),final_result=?
                WHERE run_id=? AND permit_id=? AND (permit_issued_at IS NULL OR permit_issued_at=?) AND state='publishing'
                    AND final_result IS NULL AND
                """ + UnfinishedRows.MAY_BE_CALLED_GONE)) {
            ps.setBytes(1, result);
            bindPermit(ps, 2, permit);
            ps.setTimestamp(UnfinishedRows.nameTheHost(ps, 5, host), Timestamp.from(staleBefore));
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /** Whether a permit was claimed on another host than this one. */
    boolean isElsewhere(String publishedOn) {
        return !host.id().equals(publishedOn);
    }

    /**
     * Ends the publication of a permit whose row is {@link HeldBuildRows#LONG_SILENT} and whose host is silent. Both are asked in
     * the same statement: that host may have started again, and it reads what its publisher did. So is the mark when the result
     * says that nothing was pushed. The build's lock is held, because a recovery on that host takes the lease under it.
     *
     * @param result the terminal result, encrypted for the row
     */
    boolean endsLost(LostPublication.Claimed claimed, byte[] result, Instant staleBefore) {
        RunCommand.PublishWorkRun permit = claimed.held().permit();
        String sql = claimed.mayHavePushed() ? LOST : LOST_UNSTARTED;
        try {
            return BuildTransaction.underTheLock(dataSource, permit.runId(), c -> {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setBytes(1, result);
                    bindPermit(ps, 2, permit);
                    ps.setString(5, claimed.held().publishedOn());
                    ps.setTimestamp(6, Timestamp.from(staleBefore));
                    ps.setTimestamp(7, Timestamp.from(staleBefore));
                    ps.setTimestamp(8, Timestamp.from(staleBefore));
                    return ps.executeUpdate() == 1;
                }
            });
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /** One delivery attempt gets several permits, so its id alone would let a late thread mark the next one. */
    private static void bindPermit(PreparedStatement ps, int first, RunCommand.PublishWorkRun permit) throws SQLException {
        ps.setString(first, permit.runId());
        ps.setObject(first + 1, permit.permit().deliveryAttemptId());
        ps.setTimestamp(first + 2, Timestamp.from(permit.permit().issuedAt()));
    }

    private static IllegalStateException failed(SQLException failure) {
        return new IllegalStateException("The place of a publication could not be read or recorded", failure);
    }
}
