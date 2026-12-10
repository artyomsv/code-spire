package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardQueries.Read;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Row;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Scope;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/**
 * The dashboard's finding reads: findings raised in a window, by severity and by file.
 *
 * <p>Only {@code review_finding}'s clear columns are read (severity, path, verdict, created_at); no message is
 * decrypted. Archived reviews are skipped, as on the analytics page: these answer "what the reviewer found on reviews
 * you can still open".
 *
 * <p>Each finding is in exactly one disposition, by its stored verdict: resolved; declined by a person
 * ({@code ACKNOWLEDGED}, {@code UNCHANGED}, the analytics page's set); superseded (closed by circumstance, as
 * {@code ReviewProjection} closes it); or open (no verdict yet, or {@code STILL_OPEN}).
 */
@ApplicationScoped
public class DashboardFindingQueries {

    public record SeverityCount(String severity, long raised, long resolved, long dismissed, long superseded,
                                long open) {
    }

    /** {@code workspace} and {@code slug} name the file's repository: the same path in two repositories is two files. */
    public record FileFindings(String providerType, String workspace, String slug, String path, long blockerOrMajor,
                               long minor, long infoOrNit) {
    }

    private static final String DISMISSED = "('ACKNOWLEDGED', 'UNCHANGED')";

    private static final String IN_WINDOW = """
              FROM review_finding f JOIN review_status s ON s.review_id = f.review_id
             WHERE s.archived_at IS NULL AND f.created_at >= ? AND f.created_at < ? %s
            """;

    public List<SeverityCount> severities(Read read) throws SQLException {
        String sql = """
                SELECT f.severity, COUNT(*) AS raised,
                       COUNT(*) FILTER (WHERE f.verdict = 'RESOLVED') AS resolved,
                       COUNT(*) FILTER (WHERE f.verdict IN %s) AS dismissed,
                       COUNT(*) FILTER (WHERE f.verdict = 'SUPERSEDED') AS superseded,
                       COUNT(*) FILTER (WHERE f.verdict IS NULL OR f.verdict = 'STILL_OPEN') AS open
                """.formatted(DISMISSED) + inWindow(read.window().scope()) + " GROUP BY f.severity";
        return query(read, sql, rs -> new SeverityCount(rs.getString("severity"), rs.getLong("raised"),
                rs.getLong("resolved"), rs.getLong("dismissed"), rs.getLong("superseded"), rs.getLong("open")));
    }

    public List<FileFindings> files(Read read, int limit) throws SQLException {
        String sql = """
                SELECT s.provider_type, s.workspace, s.slug, f.path,
                       COUNT(*) FILTER (WHERE f.severity IN ('BLOCKER', 'MAJOR')) AS high,
                       COUNT(*) FILTER (WHERE f.severity = 'MINOR') AS minor,
                       COUNT(*) FILTER (WHERE f.severity NOT IN ('BLOCKER', 'MAJOR', 'MINOR')) AS low
                """ + inWindow(read.window().scope())
                + " GROUP BY s.provider_type, s.workspace, s.slug, f.path"
                + " ORDER BY COUNT(*) DESC, s.workspace, s.slug, f.path LIMIT " + limit;
        return query(read, sql, rs -> new FileFindings(rs.getString("provider_type"), rs.getString("workspace"),
                rs.getString("slug"), rs.getString("path"), rs.getLong("high"), rs.getLong("minor"),
                rs.getLong("low")));
    }

    private static String inWindow(Scope scope) {
        return IN_WINDOW.formatted(scope.all() ? "" : " AND s.provider_type = ? AND s.workspace = ? AND s.slug = ? ");
    }

    private static <T> List<T> query(Read read, String sql, Row<T> row) throws SQLException {
        try (PreparedStatement ps = read.connection().prepareStatement(sql)) {
            DashboardQueries.bindWindow(ps, 1, read.window());
            return DashboardQueries.rows(ps, row);
        }
    }
}
