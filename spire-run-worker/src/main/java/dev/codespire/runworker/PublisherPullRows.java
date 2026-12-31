package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.PublisherImages.Fetch;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/** Delivery state shared by all workers. The image fingerprint is enough to isolate outcomes. */
final class PublisherPullRows {
    static final Duration LIMIT = Duration.ofMinutes(11);
    private static final String DELIVERY =
            " WHERE run_id=? AND attempt_id=? AND image_hash=sha256(convert_to(?, 'UTF8'))";

    private final DataSource source;

    PublisherPullRows(DataSource source) {
        this.source = source;
    }

    private static void identify(PreparedStatement ps, PublishWorkRun request, String image) throws SQLException {
        ps.setString(1, request.runId());
        ps.setObject(2, request.permit().deliveryAttemptId());
        ps.setString(3, image);
    }

    record Generation(UUID id, Optional<Fetch> failure) {}

    /** Lost work has a fixed end even if no worker ever writes its completion. Reading never spends a failure. */
    Optional<Generation> current(PublishWorkRun request, String image) {
        String sql = """
                SELECT pull_id, coalesce(failure, CASE WHEN deadline <= clock_timestamp() THEN 'TIMED_OUT' END)
                FROM runworker.publisher_image_pull
                """ + DELIVERY;
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            identify(ps, request, image);
            try (ResultSet row = ps.executeQuery()) {
                if (!row.next()) return Optional.empty();
                return Optional.of(new Generation(row.getObject(1, UUID.class),
                        Optional.ofNullable(row.getString(2)).map(Fetch::valueOf)));
            }
        } catch (SQLException failure) {
            throw unavailable(failure);
        }
    }

    Optional<Fetch> failure(PublishWorkRun request, String image) {
        return current(request, image).flatMap(Generation::failure);
    }

    boolean restored(PublishWorkRun request, String image, UUID generation) {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM runworker.publisher_image_pull" + DELIVERY + """
                 AND pull_id=? AND EXISTS (
                    SELECT 1 FROM runworker.work_run w WHERE w.run_id=publisher_image_pull.run_id
                    AND w.state='publishing' AND w.permit_id=publisher_image_pull.attempt_id AND w.permit_issued_at=?)
                """)) {
            identify(ps, request, image);
            ps.setObject(4, generation);
            ps.setTimestamp(5, Timestamp.from(request.permit().issuedAt()));
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw unavailable(failure);
        }
    }

    enum Decline { REFUSED, ALREADY_WAITING, REGISTERED }

    /** Reserve the deadline with the outbox row. Even death immediately after commit cannot reset it. */
    Decline decline(PublishWorkRun request, String image, UUID pull) {
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                Decline result = recordDecline(c, new Reservation(request, image, pull));
                c.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw unavailable(failure);
        }
    }

    private static Decline recordDecline(Connection c, Reservation reservation) throws SQLException {
        PublishWorkRun request = reservation.request();
        HeldBuildRows.limitLockWaits(c, Duration.between(Instant.now(), request.permit().expiresAt()));
        HeldBuildRows.lock(c, request.runId());
        if (!ready(c, request) || !WorkPublicationClaims.eligible(c, request)
                || HeldBuildRows.hasSuccessor(c, request.runId())) {
            return Decline.REFUSED;
        }
        DeclinedRows.insert(c, request, RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL);
        return reserve(c, reservation);
    }

    /** Serialize with terminal updates, including ones outside the advisory lock. */
    private static boolean ready(Connection c, PublishWorkRun request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='ready' AND NOT checkpoint_lost FOR UPDATE")) {
            ps.setString(1, request.runId());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private record Reservation(PublishWorkRun request, String image, UUID pull) {}

    private static Decline reserve(Connection c, Reservation reservation) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO runworker.publisher_image_pull(run_id,attempt_id,image_hash,pull_id,deadline)
                VALUES (?,?,sha256(convert_to(?, 'UTF8')),?,clock_timestamp() + make_interval(secs => ?))
                ON CONFLICT DO NOTHING
                """)) {
            identify(ps, reservation.request(), reservation.image());
            ps.setObject(4, reservation.pull());
            ps.setLong(5, LIMIT.toSeconds());
            return ps.executeUpdate() == 1 ? Decline.REGISTERED : Decline.ALREADY_WAITING;
        }
    }

    /** Never recreate a retired waiter or overwrite a decision, even if Docker returns after the deadline. */
    void complete(UUID pull, Fetch outcome) {
        String current = " WHERE pull_id=? AND failure IS NULL AND deadline > clock_timestamp()";
        String sql = outcome == Fetch.READY
                ? "DELETE FROM runworker.publisher_image_pull" + current
                : "UPDATE runworker.publisher_image_pull SET failure=?" + current;
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            int index = 1;
            if (outcome != Fetch.READY) {
                ps.setString(index++, outcome.name());
            }
            ps.setObject(index, pull);
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw unavailable(failure);
        }
    }

    private static IllegalStateException unavailable(SQLException failure) {
        return new IllegalStateException("Could not record or read publisher image readiness", failure);
    }
}
