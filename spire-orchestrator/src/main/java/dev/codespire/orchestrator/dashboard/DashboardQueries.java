package dev.codespire.orchestrator.dashboard;

import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * The dashboard's reads: what the charge ledger and the review read model say about one window, for the whole
 * deployment or for one repository. Every read runs on the caller's connection, so one response is one snapshot
 * ({@link dev.codespire.orchestrator.readmodel.ReadSnapshot}).
 *
 * <p>Money and tokens come from {@code llm_charge}, every charge of the window. A charge belongs to a repository
 * through its subject (a review's {@code review_status} row, a factory run's {@code factory_run} row); a charge whose
 * subject row is missing still counts for the whole deployment, and only a repository scope leaves it out. Archived
 * reviews are not filtered out, for the reason {@code SpendWindow} gives: spent money is not un-spent by tidying a row
 * away. The finding reads ({@link DashboardFindingQueries}) skip archived reviews.
 *
 * <p>A seat's charge is told apart by its payment, never by its price: {@code paid_by = 'SUBSCRIPTION'}, or a
 * credential that is a {@code SUBSCRIPTION} pool member (the rule {@code SpendWindow} uses). Its
 * {@code list_cost_millicents} is the API price, shown and never added to spend. Every money figure carries how many
 * calls it leaves out: API calls with no price ({@code unpriced}) and seat calls with no list price ({@code unlisted}),
 * so a missing price is never shown as a verified zero.
 *
 * <p>A repository is its registration ({@code repository_id}): two forges can each hold {@code group/app}, and the
 * registry tells them apart by origin. A registered subject takes the registry's coordinates, so a review and a run
 * that stored one repository's path differently (GitLab's `team`/`sub/app` or `team/sub`/`app`) are one row. A
 * review or run recorded before registration has no id and keeps its own coordinates; it is its own row, never folded
 * into a registered one.
 *
 * <p>A review ROUND is one review run of one commit: the slot part of a {@code REVIEW} or {@code RECONCILE} call ref
 * ({@code commit} or {@code commit#runN}) without the {@code @agent} suffix a multi-agent review adds. Days and hours
 * are UTC.
 */
@ApplicationScoped
public class DashboardQueries {

    /** The time unit of the token chart. */
    public enum Bucket { HOUR, DAY }

    /** The half-open time window {@code [from, to)} and the repository a read covers, kept together. */
    public record Window(Instant from, Instant to, DashboardScope scope) {
    }

    /** A read: the snapshot's connection and the window it asks about. */
    public record Read(Connection connection, Window window) {
    }

    /** {@code repositoryId} and {@code forgeOrigin} are null for rows recorded before the repository was registered. */
    public record RepositoryUse(String repositoryId, String forgeOrigin, String providerType, String workspace,
                                String slug, long tokens, long reviews, long rounds, long apiMillicents,
                                long listMillicents, long unpriced, long unlisted) {
    }

    public record Totals(long reviews, long rounds, long tokens, long apiMillicents, long listMillicents,
                         long seatCalls, long apiCalls, long unpricedApiCalls, long unlistedSeatCalls) {
    }

    public record TokenPoint(Instant at, String tokenType, long tokens) {
    }

    public record ModelUse(String model, long tokens, long calls, long apiMillicents, long listMillicents,
                           long unpriced, long unlisted) {
    }

    public record KindUse(String kind, String tokenType, long tokens) {
    }

    /**
     * One payer: {@code ref} is the ledger's credential reference (null when the charge named none), {@code label} the
     * pool member's name, {@code retired} true once it was erased (its label may since name a new member), and
     * {@code seat} the ledger's payment.
     */
    public record CredentialUse(String ref, String label, boolean retired, boolean seat, long calls, long tokens,
                                long apiMillicents, long listMillicents, long unpriced, long unlisted) {
    }

    public record DayCount(String day, long rounds) {
    }

    /** No address: a stored one may hold credentials, and the page links to the review instead. */
    public record PullRequestUse(String reviewId, long prId, String title, String status,
                                 String verdict, long rounds, long tokens, long apiMillicents, long listMillicents,
                                 long unpriced, long unlisted, Instant lastAt) {
    }

    /** Every charge with its repository, payer label, seat flag and round. Bound: from, to, then the scope's own. */
    private static final String CHARGES = """
            WITH ch AS (
              SELECT c.*, COALESCE(rp.scm_type, s.provider_type) AS provider_type,
                     COALESCE(rp.workspace, s.workspace) AS workspace, COALESCE(rp.slug, s.slug) AS slug,
                     s.author, s.author_id, s.pr_id, s.html_url,
                     s.repository_id, rp.forge_origin,
                     COALESCE(rp.forge_origin, %3$s) AS origin, h.label AS credential_label,
                     h.erased_at IS NOT NULL AS credential_erased,
                     COALESCE(c.paid_by = 'SUBSCRIPTION' OR h.auth_mode = 'SUBSCRIPTION', FALSE) AS seat,
                     CASE WHEN c.kind IN ('REVIEW', 'RECONCILE')
                          THEN c.subject_id || '|' || split_part(split_part(c.call_ref, '|', 2), '@', 1) END AS round
                FROM llm_charge c
                LEFT JOIN review_status s ON s.review_id = c.subject_id
                LEFT JOIN repository rp ON rp.id = s.repository_id
                LEFT JOIN harness_credential h ON h.id::text = c.credential_ref
               WHERE c.subject_kind = 'REVIEW' AND c.priced_at >= ? AND c.priced_at < ? %1$s
              UNION ALL
              SELECT c.*, COALESCE(rp.scm_type, r.provider_type), COALESCE(rp.workspace, r.workspace),
                     COALESCE(rp.slug, r.slug), NULL, NULL, NULL, NULL, r.repository_id, rp.forge_origin,
                     rp.forge_origin,
                     h.label, h.erased_at IS NOT NULL,
                     COALESCE(c.paid_by = 'SUBSCRIPTION' OR h.auth_mode = 'SUBSCRIPTION', FALSE), NULL
                FROM llm_charge c
                LEFT JOIN factory_run r ON r.run_id = c.subject_id
                LEFT JOIN repository rp ON rp.id = r.repository_id
                LEFT JOIN harness_credential h ON h.id::text = c.credential_ref
               WHERE c.subject_kind = 'RUN' AND c.priced_at >= ? AND c.priced_at < ? %2$s
            )
            """;

    private static final String MONEY = """
            COALESCE(SUM(cost_millicents) FILTER (WHERE NOT seat), 0)   AS api,
            COALESCE(SUM(list_cost_millicents) FILTER (WHERE seat), 0)  AS list,
            COUNT(DISTINCT call_ref) FILTER (WHERE NOT seat AND pricing_mode = 'UNKNOWN') AS unpriced,
            COUNT(DISTINCT call_ref) FILTER (WHERE seat AND list_cost_millicents IS NULL) AS unlisted
            """;

    /**
     * Repositories with a finding raised in the window, named as the charges name them. Bound: from, to. A finding is
     * counted for the window it was raised in, which need not hold a charge: a person's /finding on a review paid for
     * last week, so its repository is listed with no use rather than left out of the list a scope is picked from.
     */
    private static final String FOUND = """
            , found AS (
              SELECT DISTINCT s.repository_id, COALESCE(rp.forge_origin, %s) AS origin,
                     COALESCE(rp.scm_type, s.provider_type) AS provider_type,
                     COALESCE(rp.workspace, s.workspace) AS workspace, COALESCE(rp.slug, s.slug) AS slug
                FROM review_finding f JOIN review_status s ON s.review_id = f.review_id
                LEFT JOIN repository rp ON rp.id = s.repository_id
               WHERE s.archived_at IS NULL AND f.created_at >= ? AND f.created_at < ?
            ), used AS (
              SELECT repository_id, origin, provider_type, workspace, slug, COALESCE(SUM(tokens), 0) AS tokens,
                     COUNT(DISTINCT subject_id) FILTER (WHERE round IS NOT NULL) AS reviews,
                     COUNT(DISTINCT round) AS rounds,
            """.formatted(DashboardScope.URL_ORIGIN.formatted("s"));

    /** Every repository's use in the window, most tokens first. Never scoped: it is the list a scope is picked from. */
    public List<RepositoryUse> repositories(Read read) throws SQLException {
        Window window = new Window(read.window().from(), read.window().to(), DashboardScope.ALL);
        String sql = charges(DashboardScope.ALL) + FOUND + MONEY + """
                FROM ch WHERE slug IS NOT NULL GROUP BY repository_id, origin, provider_type, workspace, slug
            )
            SELECT * FROM used
            UNION ALL
            SELECT d.*, 0, 0, 0, 0, 0, 0, 0 FROM found d
             WHERE NOT EXISTS (SELECT 1 FROM used u WHERE u.repository_id IS NOT DISTINCT FROM d.repository_id
                                  AND u.origin IS NOT DISTINCT FROM d.origin AND u.provider_type = d.provider_type
                                  AND u.workspace = d.workspace AND u.slug = d.slug)
             ORDER BY tokens DESC, workspace, slug, origin
            """;
        try (PreparedStatement ps = read.connection().prepareStatement(sql)) {
            int next = bindWindow(ps, bindWindow(ps, 1, window), window);
            bindWindow(ps, next, window);
            return rows(ps, rs -> new RepositoryUse(rs.getString("repository_id"), rs.getString("origin"),
                    rs.getString("provider_type"), rs.getString("workspace"),
                    rs.getString("slug"), rs.getLong("tokens"), rs.getLong("reviews"), rs.getLong("rounds"),
                    rs.getLong("api"), rs.getLong("list"), rs.getLong("unpriced"), rs.getLong("unlisted")));
        }
    }

    public Totals totals(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT COUNT(DISTINCT subject_id) FILTER (WHERE round IS NOT NULL) AS reviews,
                       COUNT(DISTINCT round) AS rounds,
                       COALESCE(SUM(tokens), 0) AS tokens,
                       COUNT(DISTINCT call_ref) FILTER (WHERE seat) AS seat_calls,
                       COUNT(DISTINCT call_ref) FILTER (WHERE NOT seat) AS api_calls,
                """ + MONEY + " FROM ch";
        return query(read, sql, rs -> new Totals(rs.getLong("reviews"), rs.getLong("rounds"), rs.getLong("tokens"),
                rs.getLong("api"), rs.getLong("list"), rs.getLong("seat_calls"), rs.getLong("api_calls"),
                rs.getLong("unpriced"), rs.getLong("unlisted"))).getFirst();
    }

    public List<TokenPoint> tokensOverTime(Read read, Bucket bucket) throws SQLException {
        String unit = bucket == Bucket.HOUR ? "hour" : "day";
        String sql = charges(read.window().scope()) + """
                SELECT date_trunc('%s', priced_at AT TIME ZONE 'UTC') AS at, token_type, SUM(tokens) AS tokens
                  FROM ch GROUP BY 1, 2 ORDER BY 1, 2
                """.formatted(unit);
        // A zone-less UTC value read as a LocalDateTime: through a Timestamp the JVM's zone would move a bucket that
        // falls in its daylight-saving gap.
        return query(read, sql, rs -> new TokenPoint(rs.getObject("at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getString("token_type"), rs.getLong("tokens")));
    }

    public List<ModelUse> models(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT model, COALESCE(SUM(tokens), 0) AS tokens, COUNT(DISTINCT call_ref) AS calls,
                """ + MONEY + """
                  FROM ch GROUP BY model ORDER BY tokens DESC, model
                """;
        return query(read, sql, rs -> new ModelUse(rs.getString("model"), rs.getLong("tokens"), rs.getLong("calls"),
                rs.getLong("api"), rs.getLong("list"), rs.getLong("unpriced"), rs.getLong("unlisted")));
    }

    public List<KindUse> kinds(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT kind, token_type, COALESCE(SUM(tokens), 0) AS tokens
                  FROM ch GROUP BY kind, token_type ORDER BY kind, token_type
                """;
        return query(read, sql, rs -> new KindUse(rs.getString("kind"), rs.getString("token_type"),
                rs.getLong("tokens")));
    }

    /** Who paid, by pool member and by how the ledger says the call was paid. The key never leaves the database. */
    public List<CredentialUse> credentials(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT credential_ref AS ref, MAX(credential_label) AS label, BOOL_OR(credential_erased) AS retired,
                       seat, COUNT(DISTINCT call_ref) AS calls, COALESCE(SUM(tokens), 0) AS tokens,
                """ + MONEY + """
                  FROM ch GROUP BY credential_ref, seat ORDER BY calls DESC, label
                """;
        return query(read, sql, rs -> new CredentialUse(rs.getString("ref"), rs.getString("label"),
                rs.getBoolean("retired"), rs.getBoolean("seat"),
                rs.getLong("calls"), rs.getLong("tokens"), rs.getLong("api"), rs.getLong("list"),
                rs.getLong("unpriced"), rs.getLong("unlisted")));
    }

    /** Review rounds by the UTC day of their earliest recorded charge in the window; days with none are absent. */
    public List<DayCount> roundsPerDay(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT to_char(date_trunc('day', MIN(priced_at) AT TIME ZONE 'UTC'), 'YYYY-MM-DD') AS day, round
                  FROM ch WHERE round IS NOT NULL GROUP BY round
                """;
        String grouped = "SELECT day, COUNT(*) AS rounds FROM (" + sql + ") d GROUP BY day ORDER BY day";
        return query(read, grouped, rs -> new DayCount(rs.getString("day"), rs.getLong("rounds")));
    }

    /** For each review with a round in the window, how many rounds it had in the window. */
    public List<Long> roundsPerReview(Read read) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT COUNT(DISTINCT round) AS rounds FROM ch WHERE round IS NOT NULL GROUP BY subject_id
                """;
        return query(read, sql, rs -> rs.getLong("rounds"));
    }

    /** Pull requests with charges in the window, latest first. Only asked for with a repository scope. */
    public List<PullRequestUse> pullRequests(Read read, int limit) throws SQLException {
        String sql = charges(read.window().scope()) + """
                SELECT subject_id AS review_id, MAX(pr_id) AS pr_id, COUNT(DISTINCT round) AS rounds,
                       COALESCE(SUM(tokens), 0) AS tokens, MAX(priced_at) AS last_at,
                """ + MONEY + """
                  FROM ch WHERE subject_kind = 'REVIEW' GROUP BY subject_id
                """;
        String joined = """
                SELECT p.*, s.title, s.status, s.posted_verdict FROM (%s) p
                  JOIN review_status s ON s.review_id = p.review_id
                 ORDER BY p.last_at DESC LIMIT %d
                """.formatted(sql, limit);
        return query(read, joined, rs -> new PullRequestUse(rs.getString("review_id"), rs.getLong("pr_id"),
                rs.getString("title"), rs.getString("status"),
                rs.getString("posted_verdict"), rs.getLong("rounds"), rs.getLong("tokens"), rs.getLong("api"),
                rs.getLong("list"), rs.getLong("unpriced"), rs.getLong("unlisted"),
                rs.getTimestamp("last_at").toInstant()));
    }

    static String charges(DashboardScope scope) {
        return CHARGES.formatted(scope.reviewCondition("s"), scope.runCondition("r"),
                DashboardScope.URL_ORIGIN.formatted("s"));
    }

    interface Row<T> {
        T read(ResultSet rs) throws SQLException;
    }

    /** Binds the CHARGES parameters: the window, once for reviews and once for runs. */
    static <T> List<T> query(Read read, String sql, Row<T> row) throws SQLException {
        try (PreparedStatement ps = read.connection().prepareStatement(sql)) {
            int next = bindWindow(ps, 1, read.window());
            bindWindow(ps, next, read.window());
            return rows(ps, row);
        }
    }

    static int bindWindow(PreparedStatement ps, int start, Window window) throws SQLException {
        int i = start;
        ps.setTimestamp(i++, Timestamp.from(window.from()));
        ps.setTimestamp(i++, Timestamp.from(window.to()));
        return window.scope().bind(ps, i);
    }

    static <T> List<T> rows(PreparedStatement ps, Row<T> row) throws SQLException {
        List<T> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(row.read(rs));
            }
        }
        return out;
    }
}
