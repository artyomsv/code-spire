package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.llm.ReviewRuns;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The planned pre-post retries of the reviews ({@code review_status.retry_at}), each with the round that planned it. A round is null
 * on a header from before rounds were stored.
 */
@ApplicationScoped
public class DueRetries {

    private static final Logger LOG = Logger.getLogger(DueRetries.class);

    @Inject
    DataSource dataSource;

    @Inject
    ReviewProjection projection;

    /**
     * Claim every review whose retry has come due, clearing {@code retry_at} in the SAME statement that
     * reads it. Only one caller can win a given row, so replicas (or an overlapping sweep) cannot both
     * dispatch the same attempt — the claim IS the dispatch permit.
     *
     * <p>Skips archived reviews. {@link ReviewProjection#archiveReview} already clears {@code retry_at}, and this is
     * the second of the two defences on purpose: a due time can arrive AFTER the archive lands — from
     * a result still in flight, or a replica mid-dispatch — and resurrecting a retired review minutes
     * later is exactly the outcome archival promises will not happen.
     *
     * @return the round of each claimed review; its value can be null
     */
    public Map<String, Integer> claim(Instant now) {
        Map<String, Integer> claimed = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_status SET retry_at = NULL, updated_at = now()
                      WHERE retry_at IS NOT NULL AND retry_at <= ? AND archived_at IS NULL AND post_state IS NULL
                      RETURNING review_id, run_round
                     """)) {
            ps.setTimestamp(1, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimed.put(rs.getString("review_id"), rs.getObject("run_round", Integer.class));
                }
            }
        } catch (SQLException e) {
            // A sweep that cannot read the DB must not kill the scheduler: the next tick tries again,
            // and the rows stay claimable because nothing was cleared.
            LOG.warnf(e, "Could not claim due review retries");
            return Map.of();
        }
        claimed.keySet().forEach(this::announce);
        return claimed;
    }

    /** The claim is stored and is the only permit: a notice that fails must not lose it, nor the ones beside it. */
    private void announce(String reviewId) {
        try {
            projection.broadcast(reviewId);
        } catch (RuntimeException e) {
            LOG.warnf(e, "The claimed retry of %s could not be announced", reviewId);
        }
    }

    /**
     * Whether {@code round} is still the review's: its header names it, and no later round is stored. A header that got a
     * round after the claim is not the one a null round was claimed from.
     */
    public boolean isCurrent(String reviewId, Integer round) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT s.run_round IS NOT DISTINCT FROM ? AND COALESCE(s.run_round >= (SELECT count(*)
                              FROM event_log e WHERE e.stream_id = s.review_id AND e.event_type = ?), TRUE)
                       FROM review_status s WHERE s.review_id = ?
                     """)) {
            ps.setObject(1, round, Types.INTEGER);
            ps.setString(2, ReviewRuns.REQUEST_EVENT);
            ps.setString(3, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The round of review " + reviewId + " could not be read", e);
        }
    }

    /**
     * Put a claimed retry back on the clock. The claim already cleared the due time, so a dispatch that
     * fails afterwards would otherwise leave the review waiting on a retry nobody will send. Not when another round took
     * the header meanwhile: the retry is not its own.
     */
    public void putBack(String reviewId, Integer round, Instant dueAt) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE review_status SET retry_at = ?, updated_at = now()"
                     + " WHERE review_id = ? AND run_round IS NOT DISTINCT FROM ? AND post_state IS NULL")) {
            ps.setTimestamp(1, Timestamp.from(dueAt));
            ps.setString(2, reviewId);
            ps.setObject(3, round, Types.INTEGER);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("The retry of review " + reviewId + " could not be put back", e);
        }
    }
}
