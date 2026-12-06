package dev.codespire.worker.pipeline;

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

        /** Another handler holds a live lease: make no call; if it dies, the lease ends and a later delivery claims. */
        record Held() implements Leased {
        }
    }

    @Inject
    DataSource dataSource;

    /**
     * Claims {@code slot} for {@code lease}: won when no row exists, or the row is unposted and its lease (counted from
     * {@code created_at}) has passed. One statement, so of two concurrent callers only one can win: the second waits on
     * the first's row and then finds its lease live.
     */
    public Leased claimLeased(Slot slot, Duration lease) {
        String upsert = """
                INSERT INTO comment_idempotency (review_id, commit, anchor_key) VALUES (?, ?, ?)
                ON CONFLICT (review_id, commit, anchor_key) DO UPDATE SET created_at = now()
                WHERE comment_idempotency.posted_ref IS NULL
                  AND comment_idempotency.created_at <= now() - make_interval(secs => ?)
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(upsert)) {
            bind(ps, slot);
            ps.setDouble(4, lease.toMillis() / 1000.0);
            if (ps.executeUpdate() > 0) {
                return new Leased.Won();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency leased claim failed", e);
        }
        String posted = postedFor(slot.reviewId(), slot.commit()).get(slot.anchorKey());
        return posted == null ? new Leased.Held() : new Leased.Posted(posted);
    }

    /**
     * Takes over a slot that holds {@code expected}, an earlier attempt's kept failure, for the next attempt (review of
     * PR #502): unposted again, its lease starting now. One statement, so of two deliveries of that attempt one wins.
     */
    public boolean reclaim(Slot slot, String expected) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE comment_idempotency SET posted_ref = NULL, posted_at = NULL, created_at = now()
                 WHERE review_id = ? AND commit = ? AND anchor_key = ? AND posted_ref = ?
                """)) {
            bind(ps, slot);
            ps.setString(4, expected);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency reclaim failed", e);
        }
    }

    /** Ends an unposted claim at once, so the next delivery can claim it; a posted one (answer or failure) is kept. */
    public void release(Slot slot) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM comment_idempotency WHERE review_id = ? AND commit = ? AND anchor_key = ? AND posted_ref IS NULL")) {
            bind(ps, slot);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency release failed", e);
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
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT posted_ref FROM comment_idempotency WHERE review_id = ? AND commit = ? AND anchor_key = ?")) {
                ps.setString(1, reviewId);
                ps.setString(2, commit);
                ps.setString(3, anchorKey);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getString(1) != null) {
                        return new Claim.AlreadyPosted(rs.getString(1));
                    }
                }
            }
            return new Claim.Post(); // raced row vanished/NULL — post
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
            ps.setString(1, postedRef);
            ps.setString(2, reviewId);
            ps.setString(3, commit);
            ps.setString(4, anchorKey);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency update failed", e);
        }
    }

    /** anchorKey -> what that slot recorded, for every completed slot of this run (redelivery
     *  reconstruction). */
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
                    posted.put(rs.getString(1), rs.getString(2));
                }
            }
            return posted;
        } catch (SQLException e) {
            throw new IllegalStateException("comment_idempotency read failed", e);
        }
    }
}
