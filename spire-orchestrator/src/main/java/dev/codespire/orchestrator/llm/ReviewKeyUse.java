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
 * The API key each review round and each reply uses now ({@code review_key_use}), so every call of the round is sent
 * with one key. It does not say who paid: a call's answer names that itself, and this record is only the fallback for
 * an answer from an older worker. The slot is {@link CallRefs#reviewSlot} or {@link CallRefs#followUpSlot}, never a
 * separate agent's own slot; what an agent's call was sent with is kept beside it ({@link #recordSent}). A harness
 * review records nothing here: its run names its key.
 */
@ApplicationScoped
public class ReviewKeyUse {

    @Inject
    DataSource dataSource;

    /** One row of the record: a review and the slot of its round, its reply or one agent's call. */
    private record CallSlot(String reviewId, String slot) {
    }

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
     * another provider than the new one. So of two calls that pick at the same moment the first to record wins.
     *
     * @return the key the record holds now, from the same statement: {@code keyId}, or the winner's
     */
    public UUID record(String reviewId, String slot, UUID keyId) {
        return write(UNLESS_THE_RECORDED_KEY_CAN_PAY, new CallSlot(reviewId, slot), keyId);
    }

    /**
     * Records the key one call is sent with, whatever was recorded before: the round can go on with another key while
     * the call is out, and when the call fails the key it was sent with must be checked.
     *
     * @param callSlot {@link AgentCallSlots#sentWith}
     */
    public void recordSent(String reviewId, String callSlot, UUID keyId) {
        write(ALWAYS, new CallSlot(reviewId, callSlot), keyId);
    }

    private static final String UPSERT = """
            INSERT INTO review_key_use (review_id, slot, credential_id) VALUES (?, ?, ?)
            ON CONFLICT (review_id, slot) DO UPDATE SET chosen_at = now(), credential_id =\s""";

    private static final String ALWAYS = UPSERT + "EXCLUDED.credential_id RETURNING credential_id";

    /** A CASE and not a WHERE, because a row a WHERE leaves alone is not returned. */
    private static final String UNLESS_THE_RECORDED_KEY_CAN_PAY = UPSERT + """
            CASE WHEN EXISTS (
                      SELECT 1 FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id
                       WHERE k.id = review_key_use.credential_id
                         AND k.provider_id = (SELECT picked.provider_id FROM harness_credential picked
                                               WHERE picked.id = EXCLUDED.credential_id)
                         AND\s""" + UsableKeys.USABLE + """
            ) THEN review_key_use.credential_id ELSE EXCLUDED.credential_id END
            RETURNING credential_id
            """;

    private UUID write(String upsert, CallSlot call, UUID keyId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(upsert)) {
            ps.setString(1, call.reviewId());
            ps.setString(2, call.slot());
            ps.setObject(3, keyId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next(); // an upsert with no WHERE always returns its row
                return rs.getObject(1, UUID.class);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The key of " + call.reviewId() + " could not be recorded", e);
        }
    }
}
