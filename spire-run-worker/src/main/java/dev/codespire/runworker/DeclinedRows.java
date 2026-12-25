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

    /** A permit lives for minutes. After a day neither its copy nor its report can change anything. */
    private static void deleteOld(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM runworker.work_publication_declined WHERE expires_at < now() - interval '1 day'")) {
            ps.executeUpdate();
        }
    }

    static List<RunWorkStoreUnavailable> unreported(Connection c, int limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT run_id,attempt_id,issued_at,cause FROM runworker.work_publication_declined
                WHERE reported_at IS NULL ORDER BY random() LIMIT ?
                """)) {
            ps.setInt(1, limit);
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
