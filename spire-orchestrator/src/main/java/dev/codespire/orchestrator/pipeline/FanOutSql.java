package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** One statement at a time on the fan-out tables (V130), for {@link AgentFanOutStore} and {@link AgentCallStore}. */
final class FanOutSql {

    /** One statement's work: binds and runs it, and answers what it found. */
    interface Work<T> {
        T on(PreparedStatement ps) throws SQLException;
    }

    private final DataSource dataSource;

    FanOutSql(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Runs {@code sql} with {@code work}; a failure is thrown, so the consumer dead-letters or the sweep retries. */
    <T> T query(String about, String sql, Work<T> work) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            return work.on(ps);
        } catch (SQLException e) {
            throw new IllegalStateException("Agent fan-out statement failed for " + about, e);
        }
    }

    /** Binds the fan-out's review, commit and run from parameter {@code first} on. */
    static void bindKey(PreparedStatement ps, FanOutKey key, int first) throws SQLException {
        ps.setString(first, key.reviewId());
        ps.setString(first + 1, key.commit());
        ps.setInt(first + 2, key.run());
    }
}
