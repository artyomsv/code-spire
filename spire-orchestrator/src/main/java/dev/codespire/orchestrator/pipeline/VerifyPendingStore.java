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
 * An API review's result while its verify call runs (review quality increment 7c, V129). The saga holds the
 * {@code ReviewGenerated} before it sends {@code VerifyFindings}; the answer {@link #release releases} it and the
 * deadline sweep {@link #claimExpired claims} it, and both are one DELETE, so exactly one of them posts the review. The
 * held result is encrypted with AAD = reviewId, as every stored finding is (ADR-014).
 */
@ApplicationScoped
public class VerifyPendingStore {

    private static final Logger LOG = Logger.getLogger(VerifyPendingStore.class);

    /** A held review whose deadline passed, claimed by the sweep: post it unverified if its run is still current. */
    public record Expired(int run, ReviewGenerated generated) {
    }

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** Holds {@code generated} for {@code run} until {@code deadline}; a second hold of the same run keeps the first. */
    public void hold(ReviewGenerated generated, int run, Instant deadline) {
        String json;
        try {
            json = mapper.writeValueAsString(generated);
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO review_verify_pending (review_id, commit_sha, run, generated, deadline_at)
                     VALUES (?, ?, ?, ?, ?) ON CONFLICT (review_id, commit_sha, run) DO NOTHING
                     """)) {
            ps.setString(1, generated.reviewId());
            ps.setString(2, generated.commit());
            ps.setInt(3, run);
            ps.setString(4, encryption.encryptString(json, generated.reviewId()));
            ps.setTimestamp(5, Timestamp.from(deadline));
            ps.executeUpdate();
        } catch (SQLException e) {
            // Thrown, so the consumer dead-letters the ReviewGenerated before any VerifyFindings is sent: a verify with
            // no held result could never fall back.
            throw new IllegalStateException("Could not hold the result of " + generated.reviewId()
                    + " for its verify call", e);
        }
    }

    /** True when this answer won: the held result was still there, and is now gone. False when the sweep took it. */
    public boolean release(String reviewId, String commit, int run) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     DELETE FROM review_verify_pending WHERE review_id = ? AND commit_sha = ? AND run = ?
                     """)) {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            ps.setInt(3, run);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not release the held result of " + reviewId, e);
        }
    }

    /** Claims every held result whose deadline is at or before {@code now}; each is returned to exactly one sweep. */
    public List<Expired> claimExpired(Instant now) {
        List<Expired> claimed = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     DELETE FROM review_verify_pending WHERE deadline_at >= ?
                     RETURNING review_id, run, generated
                     """)) {
            ps.setTimestamp(1, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String reviewId = rs.getString(1);
                    ReviewGenerated generated = read(reviewId, rs.getString(3));
                    if (generated != null) {
                        claimed.add(new Expired(rs.getInt(2), generated));
                    }
                }
            }
        } catch (SQLException e) {
            // Nothing was deleted when the statement failed: the next sweep claims the same rows.
            LOG.warnf(e, "Could not claim the expired verify holds");
            return List.of();
        }
        return claimed;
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
