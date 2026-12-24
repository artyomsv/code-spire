package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import dev.codespire.http.usage.ForgeApiSources;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Forge API usage as the instances reported it (V148). A count's row keeps the larger value, so a message delivered twice
 * counts once and a window sent again with more calls wins in any order; a limit or a refusal is kept only when it is newer than the stored one, because two instances report
 * the same account and their messages arrive in any order.
 */
@ApplicationScoped
public class ForgeApiUsageStore {

    private static final String UPSERT_USAGE = """
            INSERT INTO forge_api_usage
                   (instance_id, window_start, source, method, path_template, status_class, calls, limited_calls)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (instance_id, window_start, source, method, path_template, status_class)
            DO UPDATE SET calls = GREATEST(forge_api_usage.calls, EXCLUDED.calls),
                          limited_calls = GREATEST(forge_api_usage.limited_calls, EXCLUDED.limited_calls)
            """;
    // GREATEST and not a plain replace: a window that was not acknowledged is sent again under the same start with
    // more calls in it, the message has no key, and the smaller copy may be stored last.

    private static final String UPSERT_LIMIT = """
            INSERT INTO forge_api_limit (source, resource, limit_value, remaining, used, reset_at, observed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (source, resource) DO UPDATE
               SET limit_value = EXCLUDED.limit_value, remaining = EXCLUDED.remaining, used = EXCLUDED.used,
                   reset_at = EXCLUDED.reset_at, observed_at = EXCLUDED.observed_at
             WHERE forge_api_limit.observed_at < EXCLUDED.observed_at
            """;

    private static final String UPSERT_REFUSAL = """
            INSERT INTO forge_api_refusal (source, resource, refused_at, retry_after_seconds, reset_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (source, resource) DO UPDATE
               SET refused_at = EXCLUDED.refused_at, retry_after_seconds = EXCLUDED.retry_after_seconds,
                   reset_at = EXCLUDED.reset_at
             WHERE forge_api_refusal.refused_at < EXCLUDED.refused_at
            """;

    private static final Comparator<ForgeApiUsageReported.Limit> LIMIT_KEY =
            Comparator.comparing(ForgeApiUsageReported.Limit::source)
                    .thenComparing(ForgeApiUsageReported.Limit::resource);

    private static final Comparator<ForgeApiUsageReported.Refusal> REFUSAL_KEY =
            Comparator.comparing(ForgeApiUsageReported.Refusal::source)
                    .thenComparing(ForgeApiUsageReported.Refusal::resource);

    @Inject
    DataSource dataSource;

    /**
     * The rows in key order. Two messages name the same accounts' rows; written in the order each sender first saw
     * them, two stores at once could each hold a row the other waits for, and Postgres would abort one as a deadlock
     * and lose its window. In one order for every writer, the second store just waits.
     */
    static <T> List<T> inLockOrder(List<T> rows, Comparator<T> key) {
        return rows.stream().sorted(key).toList();
    }

    /** Requests of one type from one source, summed over instances and windows. */
    public record UsageRow(String source, String method, String pathTemplate, long calls, long limitedCalls) {
    }

    public record LimitRow(String source, String resource, long limit, long remaining, long used, Instant resetAt,
                           Instant observedAt) {

        private static final int PERCENT = 100;

        /** Low only while the bucket has not reset: after its reset the stored numbers are no longer true. */
        public boolean isLow(Instant now, int lowPercent) {
            return resetAt.isAfter(now) && remaining * PERCENT < limit * lowPercent;
        }
    }

    public record RefusalRow(String source, String resource, Instant refusedAt, Integer retryAfterSeconds,
                             Instant resetAt) {
    }

    /** Stores one message whole or not at all. */
    public void store(ForgeApiUsageReported message) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                writeUsage(connection, message);
                writeLimits(connection, message);
                writeRefusals(connection, message);
                connection.commit();
            } catch (SQLException | RuntimeException failed) {
                connection.rollback();
                throw failed;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Forge API usage of " + message.instanceId() + " could not be stored", e);
        }
    }

    /** Deletes the counts of windows that started before {@code cutoff}. */
    public int deleteUsageBefore(Instant cutoff) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement =
                connection.prepareStatement("DELETE FROM forge_api_usage WHERE window_start < ?")) {
            statement.setTimestamp(1, Timestamp.from(cutoff));
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Old forge API usage could not be deleted", e);
        }
    }

    /** The counts of every window that started at or after {@code from}. */
    public List<UsageRow> usageSince(Instant from) {
        List<UsageRow> rows = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement =
                connection.prepareStatement("""
                        SELECT source, method, path_template, SUM(calls) AS calls, SUM(limited_calls) AS limited_calls
                          FROM forge_api_usage
                         WHERE window_start >= ?
                         GROUP BY source, method, path_template
                         ORDER BY source, method, path_template
                        """)) {
            statement.setTimestamp(1, Timestamp.from(from));
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    rows.add(new UsageRow(results.getString("source"), results.getString("method"),
                            results.getString("path_template"), results.getLong("calls"),
                            results.getLong("limited_calls")));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Forge API usage could not be read", e);
        }
    }

    public List<LimitRow> limits() {
        List<LimitRow> rows = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement =
                connection.prepareStatement("""
                        SELECT source, resource, limit_value, remaining, used, reset_at, observed_at
                          FROM forge_api_limit ORDER BY source, resource
                        """); ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                rows.add(new LimitRow(results.getString("source"), results.getString("resource"),
                        results.getLong("limit_value"), results.getLong("remaining"), results.getLong("used"),
                        results.getTimestamp("reset_at").toInstant(),
                        results.getTimestamp("observed_at").toInstant()));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Forge API limits could not be read", e);
        }
    }

    public List<RefusalRow> refusals() {
        List<RefusalRow> rows = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement =
                connection.prepareStatement("""
                        SELECT source, resource, refused_at, retry_after_seconds, reset_at
                          FROM forge_api_refusal ORDER BY source, resource
                        """); ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                int retryAfter = results.getInt("retry_after_seconds");
                Integer retryAfterSeconds = results.wasNull() ? null : retryAfter;
                Timestamp reset = results.getTimestamp("reset_at");
                rows.add(new RefusalRow(results.getString("source"), results.getString("resource"),
                        results.getTimestamp("refused_at").toInstant(), retryAfterSeconds,
                        reset == null ? null : reset.toInstant()));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Forge API refusals could not be read", e);
        }
    }

    private static void writeUsage(Connection connection, ForgeApiUsageReported message) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UPSERT_USAGE)) {
            for (ForgeApiUsageReported.Count count : message.counts()) {
                statement.setString(1, message.instanceId());
                statement.setTimestamp(2, Timestamp.from(message.windowStart()));
                statement.setString(3, count.source());
                statement.setString(4, count.method());
                statement.setString(5, count.pathTemplate());
                statement.setString(6, count.statusClass());
                statement.setLong(7, count.calls());
                statement.setLong(8, count.limitedCalls());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /** An unidentified source may be several accounts, so its limit is never kept, whatever a message carries. */
    private static void writeLimits(Connection connection, ForgeApiUsageReported message) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UPSERT_LIMIT)) {
            for (ForgeApiUsageReported.Limit limit : inLockOrder(message.limits(), LIMIT_KEY)) {
                if (ForgeApiSources.isUnidentified(limit.source())) {
                    continue;
                }
                statement.setString(1, limit.source());
                statement.setString(2, limit.resource());
                statement.setLong(3, limit.limit());
                statement.setLong(4, limit.remaining());
                statement.setLong(5, limit.used());
                statement.setTimestamp(6, Timestamp.from(limit.resetAt()));
                statement.setTimestamp(7, Timestamp.from(limit.observedAt()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static void writeRefusals(Connection connection, ForgeApiUsageReported message) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UPSERT_REFUSAL)) {
            for (ForgeApiUsageReported.Refusal refusal : inLockOrder(message.refusals(), REFUSAL_KEY)) {
                statement.setString(1, refusal.source());
                statement.setString(2, refusal.resource());
                statement.setTimestamp(3, Timestamp.from(refusal.refusedAt()));
                if (refusal.retryAfterSeconds() == null) {
                    statement.setNull(4, Types.INTEGER);
                } else {
                    statement.setInt(4, refusal.retryAfterSeconds());
                }
                statement.setTimestamp(5, refusal.resetAt() == null ? null : Timestamp.from(refusal.resetAt()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }
}
