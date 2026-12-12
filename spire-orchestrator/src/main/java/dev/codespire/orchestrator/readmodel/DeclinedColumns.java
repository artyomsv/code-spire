package dev.codespire.orchestrator.readmodel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The four {@code review_status} columns a decline rewrites together (round-aware re-review, slice 3), read under a
 * row lock so a review result written at the same moment is not lost. Values are stored as they are: encrypted JSON.
 */
record DeclinedColumns(String findings, String open, String posted, String reconciliation) {

    private static final String READ = """
            SELECT findings_json, open_findings_json, posted_findings_json, reconciliation_json
              FROM review_status WHERE review_id = ? FOR UPDATE
            """;

    private static final String WRITE = """
            UPDATE review_status
               SET findings_json = ?, open_findings_json = ?, posted_findings_json = ?, reconciliation_json = ?,
                   updated_at = now()
             WHERE review_id = ?
            """;

    /** The row's columns, or null when the review has no row. */
    static DeclinedColumns read(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(READ)) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new DeclinedColumns(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4)) : null;
            }
        }
    }

    /** Writes the four values, in the order {@link #read} gives them. */
    void write(Connection c, String reviewId, String[] values) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WRITE)) {
            for (int i = 0; i < values.length; i++) {
                ps.setString(i + 1, values[i]);
            }
            ps.setString(values.length + 1, reviewId);
            ps.executeUpdate();
        }
    }
}
