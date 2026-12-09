package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardQueries.Row;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Scope;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

/**
 * The dashboard's finding reads: findings raised in a period, by severity and by file.
 *
 * <p>Only {@code review_finding}'s clear columns are read (severity, path, verdict, created_at); no message is
 * decrypted. Archived reviews are skipped, as on the analytics page: these answer "what the reviewer found on reviews
 * you can still open".
 */
@ApplicationScoped
public class DashboardFindingQueries {

    public record SeverityCount(String severity, long raised, long resolved, long dismissed) {
    }

    public record FileFindings(String path, long blockerOrMajor, long minor, long infoOrNit) {
    }

    /** The verdicts that mean a person declined a finding; the analytics page's own set. */
    private static final String DISMISSED = "('ACKNOWLEDGED', 'UNCHANGED')";

    private static final String IN_PERIOD = """
              FROM review_finding f JOIN review_status s ON s.review_id = f.review_id
             WHERE s.archived_at IS NULL AND f.created_at >= ? AND f.created_at < ? %s
            """;

    @Inject
    DataSource dataSource;

    public List<SeverityCount> severities(Instant from, Instant to, Scope scope) {
        String sql = """
                SELECT f.severity, COUNT(*) AS raised,
                       COUNT(*) FILTER (WHERE f.verdict = 'RESOLVED') AS resolved,
                       COUNT(*) FILTER (WHERE f.verdict IN %s) AS dismissed
                """.formatted(DISMISSED) + inPeriod(scope) + " GROUP BY f.severity";
        return query(sql, from, to, scope, rs -> new SeverityCount(rs.getString("severity"),
                rs.getLong("raised"), rs.getLong("resolved"), rs.getLong("dismissed")));
    }

    public List<FileFindings> files(Instant from, Instant to, Scope scope, int limit) {
        String sql = """
                SELECT f.path,
                       COUNT(*) FILTER (WHERE f.severity IN ('BLOCKER', 'MAJOR')) AS high,
                       COUNT(*) FILTER (WHERE f.severity = 'MINOR') AS minor,
                       COUNT(*) FILTER (WHERE f.severity NOT IN ('BLOCKER', 'MAJOR', 'MINOR')) AS low
                """ + inPeriod(scope) + " GROUP BY f.path ORDER BY COUNT(*) DESC, f.path LIMIT " + limit;
        return query(sql, from, to, scope, rs -> new FileFindings(rs.getString("path"), rs.getLong("high"),
                rs.getLong("minor"), rs.getLong("low")));
    }

    private static String inPeriod(Scope scope) {
        return IN_PERIOD.formatted(scope.all() ? "" : " AND s.provider_type = ? AND s.workspace = ? AND s.slug = ? ");
    }

    private <T> List<T> query(String sql, Instant from, Instant to, Scope scope, Row<T> row) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            DashboardQueries.bindPeriod(ps, 1, from, to, scope);
            return DashboardQueries.rows(ps, row);
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the dashboard findings", e);
        }
    }
}
