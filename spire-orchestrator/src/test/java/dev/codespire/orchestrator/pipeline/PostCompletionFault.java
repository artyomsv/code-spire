package dev.codespire.orchestrator.pipeline;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Fail the aggregate append after projection but before the lifecycle service publishes to Kafka. */
final class PostCompletionFault implements AutoCloseable {
    private final DataSource pool;
    private final String reviewId;
    private final String name = "test_completion_" + UUID.randomUUID().toString().replace("-", "");

    PostCompletionFault(DataSource pool, String reviewId) {
        this.pool = pool;
        this.reviewId = reviewId;
    }

    // Include the entire status (stage, posted fields, verdict and revision) and encrypted pending payload.
    String snapshot() throws SQLException {
        String sql = """
                SELECT jsonb_build_object(
                    'status', to_jsonb(s), 'pending', to_jsonb(p),
                    'threads', (SELECT jsonb_agg(t ORDER BY thread_ref) FROM review_thread t
                                WHERE t.review_id = s.review_id),
                    'findings', (SELECT jsonb_agg(f ORDER BY round) FROM review_finding f
                                 WHERE f.review_id = s.review_id),
                    'history', (SELECT jsonb_agg(e ORDER BY sequence) FROM event_log e
                                WHERE e.stream_id = s.review_id))
                FROM review_status s JOIN review_post_pending p USING (review_id)
                WHERE s.review_id = ?
                """;
        try (Connection c = pool.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(5);
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    void install() throws SQLException {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.setQueryTimeout(5);
            st.execute("""
                    CREATE FUNCTION %s() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF EXISTS (SELECT 1 FROM review_event WHERE review_id = NEW.stream_id
                                   AND seq = 4 AND type = 'ThreadResolved' AND thread_ref = 'TEST-prior') THEN
                            RAISE EXCEPTION 'TEST failure after thread retry';
                        END IF;
                        RAISE EXCEPTION 'TEST missing retried thread';
                    END;
                    $$
                    """.formatted(name));
            st.execute("""
                    CREATE TRIGGER %s AFTER INSERT ON event_log FOR EACH ROW
                    WHEN (NEW.stream_id = %s AND NEW.event_type = 'ReviewCompleted')
                    EXECUTE FUNCTION %s()
                    """.formatted(name, st.enquoteLiteral(reviewId), name));
        }
    }

    void assertTriggered(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "P0001".equals(sql.getSQLState())
                    && sql.getMessage().contains("TEST failure after thread retry")) return;
        }
        fail("Expected the lifecycle trigger to observe the retried thread", failure);
    }

    @Override
    public void close() throws SQLException {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.setQueryTimeout(5);
            st.execute("DROP TRIGGER IF EXISTS " + name + " ON event_log");
            st.execute("DROP FUNCTION IF EXISTS " + name + "()");
        }
    }
}
