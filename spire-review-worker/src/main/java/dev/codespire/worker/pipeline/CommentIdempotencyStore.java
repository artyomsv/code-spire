package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Insert-before-post idempotency for comment posting (ADR-013), owned by the
 * worker (schema-per-service).
 *
 * Semantics (recovery-aware):
 * - a row with {@code posted_ref} set is PROOF of a successful post: the slot
 *   is never posted again and the stored ref is reused to reconstruct
 *   CommentsPosted on redelivery;
 * - a row with {@code posted_ref} NULL means a previous attempt claimed the
 *   slot but crashed before (or during) the post — it is RECLAIMABLE, so the
 *   retry re-posts instead of silently losing the comment.
 *
 * A row that holds a review payload rather than a ref is sealed on write and opened on read
 * ({@link SealedPayloads}, artyomsv/code-spire#529), so callers never see ciphertext.
 */
@ApplicationScoped
public class CommentIdempotencyStore {

    /** Outcome of a claim attempt. */
    public sealed interface Claim {
        /** This caller owns the slot and must post. */
        record Post() implements Claim {
        }

        /** A previous attempt already posted; reuse its comment id. */
        /**
         * What the slot recorded when it completed: the thread for an inline finding, the summary
         * comment for the summary slot, {@code bot}/{@code human} for a resolve marker. One reference per
         * slot — the adapter owns what its ids mean, so shared code never holds two of them.
         */
        record AlreadyPosted(String postedRef) implements Claim {
        }
    }

    /** One slot of the store. */
    public record Slot(String reviewId, String commit, String anchorKey) {
    }

    /**
     * Outcome of a leased claim (review agents, review of PR #502): a paid call on an unordered lane, where two
     * deliveries of one command can run at once, so an unposted slot is owned only while its lease runs.
     */
    public sealed interface Leased {
        /** This caller owns the slot until the lease ends: it makes the call. */
        record Won() implements Leased {
        }

        /** The slot already holds its answer: replay it. */
        record Posted(String postedRef) implements Leased {
        }

        /** Another handler holds a live lease: make no call; if it dies, the lease ends and a later delivery settles it. */
        record Held() implements Leased {
        }

        /**
         * This attempt's own claim, whose owner died mid-call (its lease passed with nothing kept): settled now as the
         * failure {@code postedRef}, the call's outcome unknown. Never a call: the dead owner's request may have been paid.
         */
        record Lapsed(String postedRef) implements Leased {
        }
    }

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    ReviewPartStore parts() {
        return new ReviewPartStore(dataSource, encryption);
    }

    private SealedPayloads sealing() {
        return new SealedPayloads(encryption);
    }

    /**
     * Claims {@code slot} for {@code attempt} of an agent's call under {@code lease} (V6 records the owning attempt; NULL
     * reads as 1). Won when no row exists, or when it keeps the failure of the attempt just before (the orchestrator's
     * next dispatch takes it over, review of PR #502); only Won may call. This attempt's own claim whose lease passed with
     * nothing kept is Lapsed: settled as an unknown outcome, never called again. An older attempt never takes a row over.
     * Each step is one statement, so of two concurrent callers only one wins or settles. Otherwise Posted with what the
     * row keeps for this attempt, or Held: another delivery or attempt owns it.
     */
    public Leased claimLeased(Slot slot, Duration lease, int attempt) {
        if (claimFree(slot, attempt)) {
            return new Leased.Won();
        }
        String settled = settleLapsed(slot, lease, attempt);
        if (settled != null) {
            return new Leased.Lapsed(settled);
        }
        String kept = outcome(slot, attempt);
        return kept == null ? new Leased.Held() : new Leased.Posted(kept);
    }

    /** Inserts the claim, or takes over the previous attempt's kept failure; true when this call owns it now. */
    private boolean claimFree(Slot slot, int attempt) {
        String upsert = """
                INSERT INTO comment_idempotency (review_id, commit, anchor_key, attempt) VALUES (?, ?, ?, ?)
                ON CONFLICT (review_id, commit, anchor_key) DO UPDATE
                   SET created_at = now(), attempt = EXCLUDED.attempt, posted_ref = NULL, posted_at = NULL
                 WHERE comment_idempotency.posted_ref LIKE ?
                   AND COALESCE(comment_idempotency.attempt, 1) + 1 = EXCLUDED.attempt
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(upsert)) {
            bind(ps, slot);
            ps.setInt(4, attempt);
            ps.setString(5, AgentClaims.FAILED_PREFIX + "%");
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency leased claim failed", e);
        }
    }

    /** Settles this attempt's lapsed, unposted claim as the unknown-outcome failure; that failure, or null if none. */
    private String settleLapsed(Slot slot, Duration lease, int attempt) {
        String settled = AgentClaims.encode(AgentClaims.unknownOutcome(attempt));
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE comment_idempotency SET posted_ref = ?, posted_at = now()
                 WHERE review_id = ? AND commit = ? AND anchor_key = ? AND posted_ref IS NULL
                   AND COALESCE(attempt, 1) = ? AND created_at <= now() - make_interval(secs => ?)
                """)) {
            ps.setString(1, settled);
            ps.setString(2, slot.reviewId());
            ps.setString(3, slot.commit());
            ps.setString(4, slot.anchorKey());
            ps.setInt(5, attempt);
            ps.setDouble(6, lease.toMillis() / 1000.0);
            return ps.executeUpdate() == 1 ? settled : null;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency lapsed claim settle failed", e);
        }
    }

    /** What the slot keeps for {@code attempt}, an answer or a failure; null for none, or for another attempt's row. */
    public String outcome(Slot slot, int attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT posted_ref FROM comment_idempotency
                 WHERE review_id = ? AND commit = ? AND anchor_key = ? AND COALESCE(attempt, 1) = ?
                """)) {
            bind(ps, slot);
            ps.setInt(4, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency outcome read failed", e);
        }
    }

    /** Ends {@code attempt}'s unposted claim at once; a kept answer or failure, or another attempt's claim, stays. */
    public void release(Slot slot, int attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                DELETE FROM comment_idempotency WHERE review_id = ? AND commit = ? AND anchor_key = ?
                   AND posted_ref IS NULL AND COALESCE(attempt, 1) = ?
                """)) {
            bind(ps, slot);
            ps.setInt(4, attempt);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency release failed", e);
        }
    }

    /**
     * Keeps {@code attempt}'s answer or failure only while the slot is still that attempt's unposted claim (review of
     * PR #502, H-4): a claim a later copy settled as an unknown outcome, or the next attempt took over, is never
     * overwritten. True when this statement wrote it.
     */
    public boolean storeOwned(Slot slot, int attempt, String postedRef) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE comment_idempotency SET posted_ref = ?, posted_at = now()
                 WHERE review_id = ? AND commit = ? AND anchor_key = ? AND posted_ref IS NULL
                   AND COALESCE(attempt, 1) = ?
                """)) {
            ps.setString(1, postedRef);
            ps.setString(2, slot.reviewId());
            ps.setString(3, slot.commit());
            ps.setString(4, slot.anchorKey());
            ps.setInt(5, attempt);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency owned store failed", e);
        }
    }

    private static void bind(PreparedStatement ps, Slot slot) throws SQLException {
        ps.setString(1, slot.reviewId());
        ps.setString(2, slot.commit());
        ps.setString(3, slot.anchorKey());
    }

    public Claim claim(String reviewId, String commit, String anchorKey) {
        String upsert = """
                INSERT INTO comment_idempotency (review_id, commit, anchor_key)
                VALUES (?, ?, ?)
                ON CONFLICT (review_id, commit, anchor_key)
                DO UPDATE SET created_at = now() WHERE comment_idempotency.posted_ref IS NULL
                """;
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(upsert)) {
                ps.setString(1, reviewId);
                ps.setString(2, commit);
                ps.setString(3, anchorKey);
                if (ps.executeUpdate() > 0) {
                    return new Claim.Post(); // inserted, or reclaimed a crashed claim
                }
            }
            Slot slot = new Slot(reviewId, commit, anchorKey);
            String stored = storedRef(c, slot);
            // NULL: the raced row vanished or was never posted — post
            return stored == null ? new Claim.Post() : new Claim.AlreadyPosted(sealing().opened(slot, stored));
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency claim failed", e);
        }
    }

    /** Records what the slot produced — for an inline finding, the thread a reply will arrive under. */
    public void markPosted(String reviewId, String commit, String anchorKey, String postedRef) {
        String sql = """
                UPDATE comment_idempotency SET posted_ref = ?, posted_at = now()
                WHERE review_id = ? AND commit = ? AND anchor_key = ?
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sealing().sealed(new Slot(reviewId, commit, anchorKey), postedRef));
            ps.setString(2, reviewId);
            ps.setString(3, commit);
            ps.setString(4, anchorKey);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency update failed", e);
        }
    }

    /**
     * The review payload one slot holds, opened; null when it holds none. A sealed payload that cannot be opened throws:
     * read a payload through here, never through {@link #postedFor} (review of PR artyomsv/code-spire#542).
     */
    public String payload(String reviewId, String commit, String anchorKey) {
        Slot slot = new Slot(reviewId, commit, anchorKey);
        try (Connection c = dataSource.getConnection()) {
            return sealing().opened(slot, storedRef(c, slot));
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency payload read failed", e);
        }
    }

    private static String storedRef(Connection c, Slot slot) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT posted_ref FROM comment_idempotency WHERE review_id = ? AND commit = ? AND anchor_key = ?")) {
            bind(ps, slot);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** anchorKey -> what that slot recorded, for every completed slot of this run (redelivery reconstruction). A
     *  payload that cannot be opened is left out and logged, so one bad row never stops the refs being read. */
    public Map<String, String> postedFor(String reviewId, String commit) {
        String sql = """
                SELECT anchor_key, posted_ref FROM comment_idempotency
                WHERE review_id = ? AND commit = ? AND posted_ref IS NOT NULL
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            Map<String, String> posted = new LinkedHashMap<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String opened = sealing().openedOrNull(new Slot(reviewId, commit, rs.getString(1)), rs.getString(2));
                    if (opened != null) {
                        posted.put(rs.getString(1), opened);
                    }
                }
            }
            return posted;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency read failed", e);
        }
    }
}
