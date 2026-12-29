package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Lease pending posts through result delivery. Other retries are consumed at dispatch. */
record ReviewRetryClaims(DataSource dataSource) {
    private static final Logger LOG = Logger.getLogger(ReviewRetryClaims.class);

    List<RetryClaim> take(Instant now) {
        List<RetryClaim> claimed = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_status SET retry_at = CASE WHEN post_state = 'pending' THEN ?::timestamptz END, updated_at = now()
                      WHERE retry_at IS NOT NULL AND retry_at <= ? AND archived_at IS NULL
                        AND (post_resume_at IS NULL OR post_resume_at <= ?)
                        AND (post_state IS NULL OR (post_state = 'pending' AND pr_state = 'OPEN')) AND lower(status) = 'reviewing'
                      RETURNING review_id, commit_sha, run_token, post_state, retry_at, post_revision, run_round
                     """)) {
            ps.setTimestamp(1, Timestamp.from(now.plusSeconds(120)));
            ps.setTimestamp(2, Timestamp.from(now));
            ps.setTimestamp(3, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimed.add(new RetryClaim(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getTimestamp(5), rs.getInt(6), rs.getInt(7)));
                }
            }
        } catch (SQLException e) {
            LOG.warnf(e, "Could not claim due review retries");
            return List.of();
        }
        return claimed;
    }
}
