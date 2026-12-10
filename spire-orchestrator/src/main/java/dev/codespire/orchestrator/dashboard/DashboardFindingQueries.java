package dev.codespire.orchestrator.dashboard;

import dev.codespire.orchestrator.dashboard.DashboardQueries.Read;
import dev.codespire.orchestrator.dashboard.DashboardQueries.Row;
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
 * <p>Each finding is in exactly one disposition. Hidden by a learned preference ({@code suppressed_by} set) comes
 * first: the review drops such a finding from its open set, so it is raised but never open. Otherwise by its stored
 * verdict: resolved; declined by a person ({@code ACKNOWLEDGED}); superseded (closed by circumstance, as
 * {@code ReviewProjection} closes it); or still open ({@code STILL_OPEN}, or {@code UNCHANGED}: a re-review that could
 * not inspect the file keeps the finding open, as {@code ReviewProjection} does). A row with no verdict is open only
 * once it was posted (its {@code thread_ref} set); one never posted is "not posted". That is mostly a finding raised
 * again at the anchor of one already posted: the thread stays on the earlier row ({@code FindingProjection}), the
 * verdicts judge that row, and the repeat would otherwise stay open after the review closed it. A degraded run's
 * unposted rest, and a round whose posting has not finished yet, are not posted too.
 */
@ApplicationScoped
public class DashboardFindingQueries {

    public record SeverityCount(String severity, long raised, long resolved, long dismissed, long superseded,
                                long suppressed, long unposted, long open) {
    }

    /**
     * The file's repository (its registration, else its coordinates) and path: the same path in two repositories is two
     * files. {@code repositoryId} is null before registration, and {@code forgeOrigin} is then the pull request
     * address's origin.
     */
    public record FileFindings(String repositoryId, String forgeOrigin, String providerType, String workspace,
                               String slug, String path, long blockerOrMajor, long minor, long infoOrNit) {
    }

    private static final String IN_WINDOW = """
              FROM review_finding f JOIN review_status s ON s.review_id = f.review_id
              LEFT JOIN repository rp ON rp.id = s.repository_id
             WHERE s.archived_at IS NULL AND f.created_at >= ? AND f.created_at < ? %s
            """;

    public List<SeverityCount> severities(Read read) throws SQLException {
        String sql = """
                SELECT f.severity, COUNT(*) AS raised,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NOT NULL) AS suppressed,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NULL AND f.verdict = 'RESOLVED') AS resolved,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NULL AND f.verdict = 'ACKNOWLEDGED') AS dismissed,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NULL AND f.verdict = 'SUPERSEDED') AS superseded,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NULL AND f.verdict IS NULL
                                          AND f.thread_ref IS NULL) AS unposted,
                       COUNT(*) FILTER (WHERE f.suppressed_by IS NULL
                                          AND (f.verdict IN ('STILL_OPEN', 'UNCHANGED')
                                               OR (f.verdict IS NULL AND f.thread_ref IS NOT NULL))) AS open
                """ + inWindow(read.window().scope()) + " GROUP BY f.severity";
        return query(read, sql, rs -> new SeverityCount(rs.getString("severity"), rs.getLong("raised"),
                rs.getLong("resolved"), rs.getLong("dismissed"), rs.getLong("superseded"), rs.getLong("suppressed"),
                rs.getLong("unposted"), rs.getLong("open")));
    }

    /** A file counts each finding once: a never-posted row with no verdict is mostly a repeat of a posted one. */
    private static final String NOT_A_REPEAT =
            " AND NOT (f.suppressed_by IS NULL AND f.verdict IS NULL AND f.thread_ref IS NULL) ";

    public List<FileFindings> files(Read read, int limit) throws SQLException {
        String sql = """
                SELECT s.repository_id, COALESCE(rp.forge_origin, %s) AS forge_origin,
                       COALESCE(rp.scm_type, s.provider_type) AS provider_type,
                       COALESCE(rp.workspace, s.workspace) AS workspace, COALESCE(rp.slug, s.slug) AS slug, f.path,
                       COUNT(*) FILTER (WHERE f.severity IN ('BLOCKER', 'MAJOR')) AS high,
                       COUNT(*) FILTER (WHERE f.severity = 'MINOR') AS minor,
                       COUNT(*) FILTER (WHERE f.severity NOT IN ('BLOCKER', 'MAJOR', 'MINOR')) AS low
                """.formatted(DashboardScope.URL_ORIGIN.formatted("s")) + inWindow(read.window().scope()) + NOT_A_REPEAT
                + " GROUP BY 1, 2, 3, 4, 5, 6 ORDER BY COUNT(*) DESC, 4, 5, 6 LIMIT " + limit;
        return query(read, sql, rs -> new FileFindings(rs.getString("repository_id"), rs.getString("forge_origin"),
                rs.getString("provider_type"), rs.getString("workspace"),
                rs.getString("slug"), rs.getString("path"), rs.getLong("high"), rs.getLong("minor"),
                rs.getLong("low")));
    }

    private static String inWindow(DashboardScope scope) {
        return IN_WINDOW.formatted(scope.reviewCondition("s"));
    }

    private static <T> List<T> query(Read read, String sql, Row<T> row) throws SQLException {
        try (PreparedStatement ps = read.connection().prepareStatement(sql)) {
            DashboardQueries.bindWindow(ps, 1, read.window());
            return DashboardQueries.rows(ps, row);
        }
    }
}
