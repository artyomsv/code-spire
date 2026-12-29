package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.llm.ReviewRuns;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Which run a review's header stands for, read beside the rounds that its history holds. */
@ApplicationScoped
public class CurrentRunHeader {

    @Inject
    DataSource dataSource;

    /**
     * Whether the run of {@code runToken} is no longer the review's: the header has another token, or it is behind. A round is
     * stored before its header, so a process that stopped in between leaves the token of the round before. A header
     * from before tokens or rounds were stored names none and replaces nothing.
     *
     * @throws IllegalStateException when it cannot be read: a guess would let an earlier run end the current one
     */
    public boolean isReplaced(String reviewId, String runToken) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT COALESCE(s.run_token <> ?, FALSE) OR COALESCE(s.run_round < (SELECT count(*)
                              FROM event_log e WHERE e.stream_id = s.review_id AND e.event_type = ?), FALSE)
                       FROM review_status s WHERE s.review_id = ?
                     """)) {
            ps.setString(1, runToken);
            ps.setString(2, ReviewRuns.REQUEST_EVENT);
            ps.setString(3, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The current run of review " + reviewId + " could not be read;"
                    + " check the database connection, then replay the dead-lettered result", e);
        }
    }
}
