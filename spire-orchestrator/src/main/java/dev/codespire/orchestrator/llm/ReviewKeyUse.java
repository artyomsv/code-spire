package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.UsableKeys;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * The API key each review round and each reply is paid with ({@code review_key_use}), so every call of the round uses
 * one key and each charge names it. The slot is {@link CallRefs#reviewSlot} or {@link CallRefs#followUpSlot}, never a
 * separate agent's own slot; what an agent's call was sent with is kept beside it ({@link #recordSent}). A harness
 * review records nothing here: its run names its key.
 */
@ApplicationScoped
public class ReviewKeyUse {

    @Inject
    DataSource dataSource;

    /** The key recorded for this round, also when it can no longer pay; empty when none was picked. */
    public Optional<UUID> keyOf(String reviewId, String slot) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT credential_id FROM review_key_use WHERE review_id = ? AND slot = ?")) {
            ps.setString(1, reviewId);
            ps.setString(2, slot);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getObject(1, UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The key of " + reviewId + " could not be read", e);
        }
    }

    /**
     * Records the key picked for a round. A recorded key is replaced only when it can no longer pay, or belongs to
     * another provider than the new one. So of two calls that pick at the same moment the first to record wins, and
     * the other reads the winner back with {@link #keyOf}.
     */
    public void record(String reviewId, String slot, UUID keyId) {
        write(Replace.WHEN_IT_CANNOT_PAY, reviewId, slot, keyId);
    }

    /**
     * Records the key one call is sent with, whatever was recorded before: the round can go on with another key while
     * the call is out, and its charge must name the key that paid.
     *
     * @param callSlot {@link AgentCallSlots#sentWith}
     */
    public void recordSent(String reviewId, String callSlot, UUID keyId) {
        write(Replace.ALWAYS, reviewId, callSlot, keyId);
    }

    private static final String UPSERT = """
            INSERT INTO review_key_use (review_id, slot, credential_id) VALUES (?, ?, ?)
            ON CONFLICT (review_id, slot) DO UPDATE
               SET credential_id = EXCLUDED.credential_id, chosen_at = now()
            """;

    /** When a slot's recorded key gives way to the new one, with the whole statement. */
    private enum Replace {

        ALWAYS(UPSERT),

        WHEN_IT_CANNOT_PAY(UPSERT + """
             WHERE NOT EXISTS (
                   SELECT 1 FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id
                    WHERE k.id = review_key_use.credential_id
                      AND k.provider_id = (SELECT picked.provider_id FROM harness_credential picked
                                            WHERE picked.id = EXCLUDED.credential_id)
                      AND\s""" + UsableKeys.USABLE + ")");

        private final String sql;

        Replace(String sql) {
            this.sql = sql;
        }
    }

    private void write(Replace replace, String reviewId, String slot, UUID keyId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(replace.sql)) {
            ps.setString(1, reviewId);
            ps.setString(2, slot);
            ps.setObject(3, keyId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("The key of " + reviewId + " could not be recorded", e);
        }
    }
}
