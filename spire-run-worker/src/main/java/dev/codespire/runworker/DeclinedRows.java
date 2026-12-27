package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The rows of {@link DeclinedPermits}: one for each permit that is not published, with what its report says. */
final class DeclinedRows {

    private DeclinedRows() {
    }

    /**
     * What the rows say when a permit comes.
     *
     * @param notReadyBefore earlier permits of the same delivery that went back because no publisher was ready, by any worker
     */
    record Standing(boolean isDeclined, int notReadyBefore) {
    }

    static Standing standing(Connection c, RunCommand.PublishWorkRun request) throws SQLException {
        Timestamp issuedAt = Timestamp.from(request.permit().issuedAt());
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT count(*) FILTER (WHERE issued_at=?), count(*) FILTER (WHERE issued_at<? AND cause=?)
                FROM runworker.work_publication_declined WHERE attempt_id=?
                """)) {
            ps.setTimestamp(1, issuedAt);
            ps.setTimestamp(2, issuedAt);
            ps.setString(3, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
            ps.setObject(4, request.permit().deliveryAttemptId());
            try (ResultSet row = ps.executeQuery()) {
                row.next(); // A count always has a row.
                return new Standing(row.getInt(1) > 0, row.getInt(2));
            }
        }
    }

    /** @param cause of the report, or null when the build store gave no answer. A report that is sent again says the same */
    static void insert(Connection c, RunCommand.PublishWorkRun request, String cause) throws SQLException {
        deleteOld(c);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO runworker.work_publication_declined(attempt_id,issued_at,expires_at,run_id,cause) VALUES (?,?,?,?,?)
                ON CONFLICT DO NOTHING
                """)) {
            ps.setObject(1, request.permit().deliveryAttemptId());
            ps.setTimestamp(2, Timestamp.from(request.permit().issuedAt()));
            ps.setTimestamp(3, Timestamp.from(request.permit().expiresAt()));
            ps.setString(4, request.runId());
            ps.setString(5, cause);
            ps.executeUpdate();
        }
    }

    /** Whether a permit of this build was given back for this cause. */
    static boolean isGivenBackFor(Connection c, String runId, String cause) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_publication_declined WHERE run_id=? AND cause=?")) {
            ps.setString(1, runId);
            ps.setString(2, cause);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /** A permit lives for minutes. After a day neither its copy nor its report can change anything. */
    private static void deleteOld(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM runworker.work_publication_declined WHERE expires_at < now() - interval '1 day'")) {
            ps.executeUpdate();
        }
    }

    static List<RunWorkStoreUnavailable> unreported(Connection c, UnsentRows chosen) throws SQLException {
        try (PreparedStatement ps = chosen.prepared(c,
                "SELECT run_id,attempt_id,issued_at,cause FROM runworker.work_publication_declined WHERE reported_at IS NULL")) {
            List<RunWorkStoreUnavailable> reports = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    reports.add(new RunWorkStoreUnavailable(rows.getString(1), rows.getObject(2, UUID.class),
                            rows.getTimestamp(3).toInstant(), rows.getString(4)));
                }
            }
            return List.copyOf(reports);
        }
    }
}
