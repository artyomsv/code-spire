package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Separate from the resettable anchor slots. Completed results must survive a forced re-run. */
class ReviewPartStore {
    static final class Busy extends RuntimeException {}

    record Key(String reviewId, String head, String token, int part) {
        String aad() {
            return AgentReviewWorker.aad(reviewId, head, "review-part:" + part + ":" + token);
        }

        void bind(PreparedStatement ps) throws SQLException {
            ps.setString(1, reviewId);
            ps.setString(2, head);
            ps.setString(3, token);
            ps.setInt(4, part);
        }
    }

    private final DataSource source;
    private final EncryptionService encryption;

    ReviewPartStore(DataSource source, EncryptionService encryption) {
        this.source = source;
        this.encryption = encryption;
    }

    /** A transaction owns only the lock. Checkpoints commit independently, including before each POST. */
    <T> T exclusive(Key key, java.util.function.Supplier<T> work) {
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))")) {
                ps.setString(1, key.aad());
                try (java.sql.ResultSet rows = ps.executeQuery()) {
                    rows.next();
                    if (!rows.getBoolean(1)) throw new Busy();
                }
                return work.get();
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not own review delivery", e);
        }
    }

    String load(Key key) {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT receipt FROM review_part WHERE review_id = ? AND head = ? AND run_token = ? AND part = ?
                """)) {
            key.bind(ps);
            try (java.sql.ResultSet rows = ps.executeQuery()) {
                return rows.next() ? encryption.decryptString(rows.getString(1), key.aad()) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read review delivery", e);
        }
    }

    void save(Key key, String json) {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO review_part (review_id, head, run_token, part, receipt) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (review_id, head, run_token, part) DO UPDATE SET receipt = EXCLUDED.receipt
                """)) {
            key.bind(ps);
            ps.setString(5, encryption.encryptString(json, key.aad()));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save review delivery", e);
        }
    }
}
