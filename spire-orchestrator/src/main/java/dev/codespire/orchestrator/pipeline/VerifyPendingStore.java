package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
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

/**
 * An API review's post obligation while its verify call runs (review quality increment 7c, V129). The saga
 * {@link #hold holds} the review's result before it sends {@code VerifyFindings}. The first of the answer
 * ({@link #claimForAnswer}) and the deadline ({@link #claimDue}) becomes the winner, stores what it will post and leases
 * the row; the row is removed ({@link #done}) only after the post was sent. A crash or a failed send leaves the row, and
 * {@link #claimDue} hands it out again when the lease ends, so a paid review is always posted, by exactly one winner.
 * Results are stored encrypted with AAD = reviewId, as every stored finding is (ADR-014).
 */
@ApplicationScoped
public class VerifyPendingStore {

    private static final Logger LOG = Logger.getLogger(VerifyPendingStore.class);

    /** Who won the post: the verify call's answer (post it verified) or the deadline (post the original unverified). */
    public enum Winner { ANSWER, DEADLINE }

    /** A post obligation handed to the sweep: post {@code post}, the way {@code winner} says, for {@code run}. */
    public record Due(int run, Winner winner, ReviewGenerated post) {
    }

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** Holds {@code generated} for {@code run} until {@code deadline}; a second hold of the same run keeps the first. */
    public void hold(ReviewGenerated generated, int run, Instant deadline) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO review_verify_pending (review_id, commit_sha, run, generated, deadline_at)
                     VALUES (?, ?, ?, ?, ?) ON CONFLICT (review_id, commit_sha, run) DO NOTHING
                     """)) {
            ps.setString(1, generated.reviewId());
            ps.setString(2, generated.commit());
            ps.setInt(3, run);
            ps.setString(4, write(generated));
            ps.setTimestamp(5, Timestamp.from(deadline));
            ps.executeUpdate();
        } catch (SQLException e) {
            // Thrown, so the consumer dead-letters the ReviewGenerated before any VerifyFindings is sent: a verify with
            // no hold could never fall back.
            throw new IllegalStateException("Could not hold the result of " + generated.reviewId()
                    + " for its verify call", e);
        }
    }

    /**
     * True when the answer may post {@code verified}: the deadline has not won. The answer becomes the winner, its result
     * is stored, and the row is leased until {@code leaseUntil}, so a post that fails is posted again by the sweep. A
     * redelivered answer after a crash wins again and posts the same result; the post is idempotent downstream.
     */
    public boolean claimForAnswer(ReviewGenerated verified, int run, Instant leaseUntil) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_verify_pending SET winner = 'ANSWER', post = ?, deadline_at = ?
                      WHERE review_id = ? AND commit_sha = ? AND run = ? AND (winner IS NULL OR winner = 'ANSWER')
                     """)) {
            ps.setString(1, write(verified));
            ps.setTimestamp(2, Timestamp.from(leaseUntil));
            ps.setString(3, verified.reviewId());
            ps.setString(4, verified.commit());
            ps.setInt(5, run);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not claim the post of " + verified.reviewId(), e);
        }
    }

    /**
     * Every obligation whose deadline or lease has passed, leased again until {@code leaseUntil}. An unanswered hold
     * becomes the deadline's: it posts the original result. An obligation already won (by either side) whose post never
     * completed is handed out again with what it posts.
     */
    public List<Due> claimDue(Instant now, Instant leaseUntil) {
        List<Due> claimed = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_verify_pending
                        SET winner = COALESCE(winner, 'DEADLINE'), post = COALESCE(post, generated), deadline_at = ?
                      WHERE deadline_at <= ?
                     RETURNING review_id, run, winner, post
                     """)) {
            ps.setTimestamp(1, Timestamp.from(leaseUntil));
            ps.setTimestamp(2, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ReviewGenerated post = read(rs.getString(1), rs.getString(4));
                    if (post != null) {
                        claimed.add(new Due(rs.getInt(2), Winner.valueOf(rs.getString(3)), post));
                    }
                }
            }
        } catch (SQLException e) {
            // Nothing changed when the statement failed: the next sweep claims the same rows.
            LOG.warnf(e, "Could not claim the due verify posts");
            return List.of();
        }
        return claimed;
    }

    /** The post was sent: the obligation is over. */
    public void done(String reviewId, String commit, int run) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     DELETE FROM review_verify_pending WHERE review_id = ? AND commit_sha = ? AND run = ?
                     """)) {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            ps.setInt(3, run);
            ps.executeUpdate();
        } catch (SQLException e) {
            // The post was sent; a leftover row is posted again when its lease ends, and the post is idempotent.
            LOG.warnf(e, "Could not remove the finished verify post of %s", reviewId);
        }
    }

    private String write(ReviewGenerated generated) {
        try {
            return encryption.encryptString(mapper.writeValueAsString(generated), generated.reviewId());
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private ReviewGenerated read(String reviewId, String stored) {
        try {
            return mapper.readValue(encryption.decryptString(stored, reviewId), ReviewGenerated.class);
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.errorf(e, "The held result of %s could not be read; it stays reviewing until it is re-run", reviewId);
            return null;
        }
    }
}
