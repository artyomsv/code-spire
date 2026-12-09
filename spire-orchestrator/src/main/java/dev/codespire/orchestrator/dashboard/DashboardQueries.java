package dev.codespire.orchestrator.dashboard;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * The dashboard's reads: what the charge ledger and the review read model say about one period, for the whole
 * deployment or for one repository.
 *
 * <p>Money and tokens come from {@code llm_charge}. A charge belongs to a repository through its subject: a review's
 * {@code review_status} row, or a factory run's {@code factory_run} row. Archived reviews are NOT filtered out of the
 * money and token reads, for the reason {@code SpendWindow} gives: spent money is not un-spent by tidying a row away.
 * The finding reads ({@link DashboardFindingQueries}) skip archived reviews, as the analytics page does, because those answer "what the reviewer
 * found on reviews you can still open".
 *
 * <p>A seat's charge is told apart by its payment, never by its price: {@code paid_by = 'SUBSCRIPTION'}, or a
 * credential that is a {@code SUBSCRIPTION} pool member (the rule {@code SpendWindow} uses). Its
 * {@code cost_millicents} is an asserted zero and its {@code list_cost_millicents} is the API price, which is shown
 * and never added to spend.
 *
 * <p>A review ROUND is one review run of one commit: the slot part of a {@code REVIEW} or {@code RECONCILE} call ref
 * ({@code commit} or {@code commit#runN}) without the {@code @agent} suffix a multi-agent review adds, so the agents of
 * one round are one round.
 *
 * <p>Days and hours are UTC.
 */
@ApplicationScoped
public class DashboardQueries {

    /** The time unit of the token chart. */
    public enum Bucket { HOUR, DAY }

    /** Which repository, or null for the whole deployment. */
    public record Scope(String providerType, String workspace, String slug) {

        static final Scope ALL = new Scope(null, null, null);

        boolean all() {
            return workspace == null;
        }
    }

    public record RepositoryUse(String providerType, String workspace, String slug, long tokens, long reviews,
                                long rounds, long apiMillicents, long listMillicents) {
    }

    public record Totals(long reviews, long rounds, long tokens, long apiMillicents, long listMillicents,
                         long seatCalls, long apiCalls, long unpricedApiCalls) {
    }

    public record TokenPoint(Instant at, String tokenType, long tokens) {
    }

    public record ModelUse(String model, long tokens, long calls, long apiMillicents, long listMillicents) {
    }

    public record KindUse(String kind, String tokenType, long tokens) {
    }

    /** {@code label} and {@code authMode} are null when the charge named no pool member (an API provider's call). */
    public record CredentialUse(String label, String authMode, long calls, long tokens, long apiMillicents,
                                long listMillicents) {
    }

    public record DayCount(String day, long rounds) {
    }

    public record AuthorUse(String author, long pullRequests, long rounds) {
    }

    public record PullRequestUse(String reviewId, long prId, String title, String htmlUrl, String status,
                                 String verdict, long rounds, long tokens, long apiMillicents, long listMillicents,
                                 Instant lastAt) {
    }

    /**
     * Every charge with its repository, its seat flag and its round. Bound parameters: from, to, then the scope's
     * three when the scope names a repository.
     */
    private static final String CHARGES = """
            WITH ch AS (
              SELECT c.*, s.provider_type, s.workspace, s.slug, s.author, s.pr_id,
                     (c.paid_by = 'SUBSCRIPTION' OR h.auth_mode = 'SUBSCRIPTION') AS seat,
                     CASE WHEN c.kind IN ('REVIEW', 'RECONCILE')
                          THEN c.subject_id || '|' || split_part(split_part(c.call_ref, '|', 2), '@', 1) END AS round
                FROM llm_charge c
                JOIN review_status s ON c.subject_kind = 'REVIEW' AND s.review_id = c.subject_id
                LEFT JOIN harness_credential h ON h.id::text = c.credential_ref
               WHERE c.priced_at >= ? AND c.priced_at < ? %1$s
              UNION ALL
              SELECT c.*, r.provider_type, r.workspace, r.slug, NULL, NULL,
                     (c.paid_by = 'SUBSCRIPTION' OR h.auth_mode = 'SUBSCRIPTION') AS seat,
                     NULL AS round
                FROM llm_charge c
                JOIN factory_run r ON c.subject_kind = 'RUN' AND r.run_id = c.subject_id
                LEFT JOIN harness_credential h ON h.id::text = c.credential_ref
               WHERE c.priced_at >= ? AND c.priced_at < ? %2$s
            )
            """;

    private static final String MONEY = """
            COALESCE(SUM(cost_millicents) FILTER (WHERE seat IS NOT TRUE), 0)     AS api,
            COALESCE(SUM(list_cost_millicents) FILTER (WHERE seat IS TRUE), 0)    AS list
            """;

    @Inject
    DataSource dataSource;

    /** Every repository's use in the period, most tokens first. Never scoped: it is the list a scope is picked from. */
    public List<RepositoryUse> repositories(Instant from, Instant to) {
        String sql = charges(Scope.ALL) + """
                SELECT provider_type, workspace, slug, COALESCE(SUM(tokens), 0) AS tokens,
                       COUNT(DISTINCT subject_id) FILTER (WHERE round IS NOT NULL) AS reviews,
                       COUNT(DISTINCT round) AS rounds,
                """ + MONEY + """
                  FROM ch GROUP BY provider_type, workspace, slug
                 ORDER BY tokens DESC, workspace, slug
                """;
        return query(sql, from, to, Scope.ALL, rs -> new RepositoryUse(rs.getString("provider_type"),
                rs.getString("workspace"), rs.getString("slug"), rs.getLong("tokens"), rs.getLong("reviews"),
                rs.getLong("rounds"), rs.getLong("api"), rs.getLong("list")));
    }

    public Totals totals(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT COUNT(DISTINCT subject_id) FILTER (WHERE round IS NOT NULL) AS reviews,
                       COUNT(DISTINCT round) AS rounds,
                       COALESCE(SUM(tokens), 0) AS tokens,
                       COUNT(DISTINCT call_ref) FILTER (WHERE seat IS TRUE) AS seat_calls,
                       COUNT(DISTINCT call_ref) FILTER (WHERE seat IS NOT TRUE) AS api_calls,
                       COUNT(DISTINCT call_ref) FILTER (WHERE seat IS NOT TRUE AND pricing_mode = 'UNKNOWN')
                           AS unpriced,
                """ + MONEY + " FROM ch";
        List<Totals> rows = query(sql, from, to, scope, rs -> new Totals(rs.getLong("reviews"), rs.getLong("rounds"),
                rs.getLong("tokens"), rs.getLong("api"), rs.getLong("list"), rs.getLong("seat_calls"),
                rs.getLong("api_calls"), rs.getLong("unpriced")));
        return rows.getFirst();
    }

    public List<TokenPoint> tokensOverTime(Instant from, Instant to, Scope scope, Bucket bucket) {
        String unit = bucket == Bucket.HOUR ? "hour" : "day";
        String sql = charges(scope) + """
                SELECT date_trunc('%s', priced_at AT TIME ZONE 'UTC') AS at, token_type, SUM(tokens) AS tokens
                  FROM ch GROUP BY 1, 2 ORDER BY 1, 2
                """.formatted(unit);
        return query(sql, from, to, scope, rs -> new TokenPoint(
                rs.getTimestamp("at").toLocalDateTime().toInstant(ZoneOffset.UTC),
                rs.getString("token_type"), rs.getLong("tokens")));
    }

    public List<ModelUse> models(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT model, COALESCE(SUM(tokens), 0) AS tokens, COUNT(DISTINCT call_ref) AS calls,
                """ + MONEY + """
                  FROM ch GROUP BY model ORDER BY tokens DESC, model
                """;
        return query(sql, from, to, scope, rs -> new ModelUse(rs.getString("model"), rs.getLong("tokens"),
                rs.getLong("calls"), rs.getLong("api"), rs.getLong("list")));
    }

    public List<KindUse> kinds(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT kind, token_type, COALESCE(SUM(tokens), 0) AS tokens
                  FROM ch GROUP BY kind, token_type ORDER BY kind, token_type
                """;
        return query(sql, from, to, scope, rs -> new KindUse(rs.getString("kind"), rs.getString("token_type"),
                rs.getLong("tokens")));
    }

    /** Who paid. The label is the pool member's own; the stored key and account never leave the database. */
    public List<CredentialUse> credentials(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT h.label AS label, h.auth_mode AS auth_mode, COUNT(DISTINCT ch.call_ref) AS calls,
                       COALESCE(SUM(ch.tokens), 0) AS tokens,
                       COALESCE(SUM(ch.cost_millicents) FILTER (WHERE ch.seat IS NOT TRUE), 0)  AS api,
                       COALESCE(SUM(ch.list_cost_millicents) FILTER (WHERE ch.seat IS TRUE), 0) AS list
                  FROM ch LEFT JOIN harness_credential h ON h.id::text = ch.credential_ref
                 GROUP BY h.label, h.auth_mode ORDER BY calls DESC, label
                """;
        return query(sql, from, to, scope, rs -> new CredentialUse(rs.getString("label"), rs.getString("auth_mode"),
                rs.getLong("calls"), rs.getLong("tokens"), rs.getLong("api"), rs.getLong("list")));
    }

    /** Review rounds started per UTC day; days with none are absent. */
    public List<DayCount> roundsPerDay(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT to_char(date_trunc('day', MIN(priced_at) AT TIME ZONE 'UTC'), 'YYYY-MM-DD') AS day, round
                  FROM ch WHERE round IS NOT NULL GROUP BY round
                """;
        String grouped = "SELECT day, COUNT(*) AS rounds FROM (" + sql + ") d GROUP BY day ORDER BY day";
        return query(grouped, from, to, scope, rs -> new DayCount(rs.getString("day"), rs.getLong("rounds")));
    }

    /** For each review with a round in the period, how many rounds it had in the period. */
    public List<Long> roundsPerReview(Instant from, Instant to, Scope scope) {
        String sql = charges(scope) + """
                SELECT COUNT(DISTINCT round) AS rounds FROM ch WHERE round IS NOT NULL GROUP BY subject_id
                """;
        return query(sql, from, to, scope, rs -> rs.getLong("rounds"));
    }

    /** PR authors by the pull requests reviewed in the period; the author is the name the forge showed. */
    public List<AuthorUse> authors(Instant from, Instant to, Scope scope, int limit) {
        String sql = charges(scope) + """
                SELECT author, COUNT(DISTINCT subject_id) AS prs, COUNT(DISTINCT round) AS rounds
                  FROM ch WHERE round IS NOT NULL AND author IS NOT NULL AND author <> ''
                 GROUP BY author ORDER BY prs DESC, author LIMIT %d
                """.formatted(limit);
        return query(sql, from, to, scope, rs -> new AuthorUse(rs.getString("author"), rs.getLong("prs"),
                rs.getLong("rounds")));
    }

    /** Pull requests with charges in the period, latest first. Only asked for with a repository scope. */
    public List<PullRequestUse> pullRequests(Instant from, Instant to, Scope scope, int limit) {
        String sql = charges(scope) + """
                SELECT ch.subject_id AS review_id, MAX(ch.pr_id) AS pr_id, COUNT(DISTINCT ch.round) AS rounds,
                       COALESCE(SUM(ch.tokens), 0) AS tokens, MAX(ch.priced_at) AS last_at,
                       COALESCE(SUM(ch.cost_millicents) FILTER (WHERE ch.seat IS NOT TRUE), 0)  AS api,
                       COALESCE(SUM(ch.list_cost_millicents) FILTER (WHERE ch.seat IS TRUE), 0) AS list
                  FROM ch WHERE ch.subject_kind = 'REVIEW' GROUP BY ch.subject_id
                """;
        String joined = """
                SELECT p.*, s.title, s.html_url, s.status, s.posted_verdict FROM (%s) p
                  JOIN review_status s ON s.review_id = p.review_id
                 ORDER BY p.last_at DESC LIMIT %d
                """.formatted(sql, limit);
        return query(joined, from, to, scope, rs -> new PullRequestUse(rs.getString("review_id"), rs.getLong("pr_id"),
                rs.getString("title"), rs.getString("html_url"), rs.getString("status"),
                rs.getString("posted_verdict"), rs.getLong("rounds"), rs.getLong("tokens"), rs.getLong("api"),
                rs.getLong("list"), rs.getTimestamp("last_at").toInstant()));
    }

    private static String charges(Scope scope) {
        String review = scope.all() ? "" : " AND s.provider_type = ? AND s.workspace = ? AND s.slug = ? ";
        String run = scope.all() ? "" : " AND r.provider_type = ? AND r.workspace = ? AND r.slug = ? ";
        return CHARGES.formatted(review, run);
    }

    interface Row<T> {
        T read(ResultSet rs) throws SQLException;
    }

    /** Binds the CHARGES parameters: the period and the scope, once for reviews and once for runs. */
    private <T> List<T> query(String sql, Instant from, Instant to, Scope scope, Row<T> row) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            int i = bindPeriod(ps, 1, from, to, scope);
            bindPeriod(ps, i, from, to, scope);
            return rows(ps, row);
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the dashboard", e);
        }
    }

    static int bindPeriod(PreparedStatement ps, int start, Instant from, Instant to, Scope scope)
            throws SQLException {
        int i = start;
        ps.setTimestamp(i++, Timestamp.from(from));
        ps.setTimestamp(i++, Timestamp.from(to));
        if (!scope.all()) {
            ps.setString(i++, scope.providerType());
            ps.setString(i++, scope.workspace());
            ps.setString(i++, scope.slug());
        }
        return i;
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
