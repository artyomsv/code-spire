package dev.codespire.orchestrator.readmodel;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Allocate the next per-review sequence inside each INSERT, guarded by the unique constraint from V6. */
final class EventLines {

    private static final String UNIQUE_VIOLATION = "23505";
    private static final int SEQ_RETRY_LIMIT = 50;

    private static final String INSERT = """
            INSERT INTO review_event (review_id, seq, lane, type, detail, thread_ref, comment_id)
            SELECT ?, COALESCE(MAX(seq), 0) + 1, ?, ?, ?, ?, ? FROM review_event WHERE review_id = ?
            """;

    private static final String TRANSACTIONAL_INSERT = INSERT
            + "ON CONFLICT ON CONSTRAINT uq_review_event_seq DO NOTHING";

    private EventLines() {
    }

    static void append(DataSource dataSource, EventLine line) {
        for (int attempt = 1; ; attempt++) {
            boolean standalone = false;
            try (Connection c = dataSource.getConnection()) {
                standalone = c.getAutoCommit();
                if (standalone) {
                    insert(c, line, INSERT);
                } else {
                    insertInTransaction(c, line);
                }
                return;
            } catch (SQLException e) {
                // Only an auto-commit writer can recover from 23505 by borrowing another connection.
                if (!standalone || !UNIQUE_VIOLATION.equals(e.getSQLState()) || attempt == SEQ_RETRY_LIMIT) {
                    throw new IllegalStateException("review_event write failed for " + line.reviewId(), e);
                }
            }
        }
    }

    /**
     * Keep the caller's earlier writes intact. A sequence conflict inserts zero rows without aborting
     * the transaction. At READ COMMITTED the next statement sees the winner's newly committed maximum.
     */
    static void insertInTransaction(Connection c, EventLine line) throws SQLException {
        for (int attempt = 1; attempt <= SEQ_RETRY_LIMIT; attempt++) {
            if (insert(c, line, TRANSACTIONAL_INSERT) != 0) return;
        }
        throw new SQLException("Could not allocate a review_event sequence for " + line.reviewId()
                + " after " + SEQ_RETRY_LIMIT + " attempts");
    }

    private static int insert(Connection c, EventLine line, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, line.reviewId());
            ps.setString(2, line.lane());
            ps.setString(3, line.type());
            ps.setString(4, line.detail() == null ? "" : line.detail());
            ps.setString(5, line.threadRef());
            ps.setString(6, line.commentId());
            ps.setString(7, line.reviewId());
            return ps.executeUpdate();
        }
    }
}
