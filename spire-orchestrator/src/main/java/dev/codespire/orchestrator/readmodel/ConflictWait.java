package dev.codespire.orchestrator.readmodel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Whether one review waits on a conflict, for its detail page: the same rule as {@link ReviewSummarySql}'s column. */
final class ConflictWait {

    private ConflictWait() {
    }

    static boolean of(Connection connection, String reviewId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM review_checks_wait cw"
                + " JOIN review_status rs ON rs.review_id = cw.review_id AND rs.commit_sha = cw.head_commit"
                + " WHERE cw.review_id = ? AND rs.status = 'waiting_for_checks' AND cw.state = 'waiting' AND cw.conflicting")) {
            statement.setString(1, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }
}
