package dev.codespire.orchestrator.dlq;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Hand-rolled JDBC over {@code dlq_entry} (V15) — persisted dead-letter records for inspection + replay. */
@ApplicationScoped
public class DlqRepository {

    @Inject
    DataSource dataSource;

<<<<<<< HEAD
    public void record(DlqInsert entry) {
=======
    @Inject
    DlqPayloads payloads;

    public record Input(UUID id, String key, String reason, String payload) {
        @Override public String toString() {
            return "Dead-letter entry " + id;
        }
    }

    public void record(Input input) {
        DlqPayloads.Sealed sealed = payloads.seal(input.id(), input.payload());
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
<<<<<<< HEAD
                     INSERT INTO dlq_entry (id, kafka_key, message_type, original_topic, reason, payload)
                     VALUES (?, ?, ?, ?, ?, ?)
                     ON CONFLICT (id) DO NOTHING
=======
                     INSERT INTO dlq_entry (id, kafka_key, message_type, original_topic, reason, payload,
                                            payload_encrypted, review_id, thread_ref, comment_id)
                     VALUES (?, ?, ?, ?, ?, ?, TRUE, ?, ?, ?)
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
                     """)) {
<<<<<<< HEAD
            ps.setObject(1, entry.id());
            ps.setString(2, entry.kafkaKey());
            ps.setString(3, entry.messageType());
            ps.setString(4, entry.originalTopic());
            ps.setString(5, entry.reason());
            ps.setString(6, entry.payload());
=======
            ps.setObject(1, input.id());
            ps.setString(2, input.key());
            ps.setString(3, sealed.type());
            ps.setString(4, DlqTopics.forType(sealed.type()));
            ps.setString(5, input.reason());
            ps.setString(6, sealed.ciphertext());
            ps.setString(7, sealed.reviewId());
            ps.setString(8, sealed.threadRef());
            ps.setString(9, sealed.commentId());
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
            ps.executeUpdate();
        } catch (SQLException e) {
<<<<<<< HEAD
            throw new IllegalStateException("Failed to record dead-letter entry " + entry.id(), e);
=======
            // PostgreSQL can include the failing row in its diagnostic.
            throw new DlqStorageFailure("Failed to record dead-letter entry", input.id(), e);
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
        }
    }

    public List<DlqEntry> list(boolean pendingOnly) {
        String sql = "SELECT * FROM dlq_entry"
                + (pendingOnly ? " WHERE status = 'pending'" : "")
                + " ORDER BY created_at DESC";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<DlqEntry> out = new ArrayList<>();
            while (rs.next()) {
                out.add(toEntry(rs, true));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list dead-letter entries", e);
        }
    }

    public Optional<DlqEntry> get(UUID id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM dlq_entry WHERE id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(toEntry(rs, false)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load dead-letter entry " + id, e);
        }
    }

    /** Pending entries only — a count, so the panel never loads payloads it will not show. */
    public int countPending() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM dlq_entry WHERE status = 'pending'");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to count pending dead-letter entries", e);
        }
    }

    /** When the newest pending entry was recorded, or null when none is pending: the attention row's time. */
    public Instant newestPendingAt() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT max(created_at) FROM dlq_entry WHERE status = 'pending'");
             ResultSet rs = ps.executeQuery()) {
            Timestamp newest = rs.next() ? rs.getTimestamp(1) : null;
            return newest == null ? null : newest.toInstant();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the newest pending dead-letter entry", e);
        }
    }

    sealed interface Replay {
        record Missing() implements Replay {}
        record Conflict(String status) implements Replay {}
        record Replayed(DlqEntry entry) implements Replay {}
    }

    Replay replay(UUID id, DlqReplayProducer producer) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Replay result = replayLocked(connection, id, producer);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Failed to replay dead-letter entry " + id);
        }
    }

    private Replay replayLocked(Connection connection, UUID id, DlqReplayProducer producer) throws SQLException {
        DlqEntry entry;
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT * FROM dlq_entry WHERE id = ? FOR UPDATE")) {
            select.setObject(1, id);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    return new Replay.Missing();
                }
                String status = row.getString("status");
                if (!"pending".equals(status)) {
                    return new Replay.Conflict(status);
                }
                entry = toEntry(row, false);
            }
        }

        // A database failure after Kafka confirms can still cause a duplicate on retry.
        publish(entry, producer);
        if (!updateStatus(connection, id, "replayed")) {
            throw new IllegalStateException("Failed to mark dead-letter entry replayed " + id);
        }
        return new Replay.Replayed(new DlqEntry(entry.id(), entry.kafkaKey(), entry.messageType(),
                entry.originalTopic(), entry.reason(), entry.payload(), "replayed", entry.createdAt()));
    }

    private static void publish(DlqEntry entry, DlqReplayProducer producer) {
        try {
            producer.publish(entry.originalTopic(), entry.kafkaKey(), entry.payload());
        } catch (RuntimeException failure) {
            String detail = failure instanceof DlqReplayProducer.PublishFailure
                    ? failure.getMessage() : entry.originalTopic() + " " + failure.getClass().getSimpleName();
            throw new IllegalStateException("Failed to publish dead-letter entry " + entry.id() + " (" + detail + ")");
        }
    }

    public boolean markDiscarded(UUID id) {
        try (Connection connection = dataSource.getConnection()) {
            return updateStatus(connection, id, "discarded");
        } catch (SQLException failure) {
            throw new IllegalStateException("Failed to discard dead-letter entry " + id);
        }
    }

    private static boolean updateStatus(Connection connection, UUID id, String status) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE dlq_entry SET status = ?, updated_at = now() WHERE id = ? AND status = 'pending'")) {
            ps.setString(1, status);
            ps.setObject(2, id);
            return ps.executeUpdate() == 1;
        }
    }

    private DlqEntry toEntry(ResultSet rs, boolean listing) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String payload;
        if (!rs.getBoolean("payload_encrypted")) {
            if (!listing) throw new IllegalStateException("Dead-letter payload migration required " + id);
            payload = "[Awaiting encryption]";
        } else {
            try {
                payload = payloads.open(id, rs.getString("payload"));
            } catch (IllegalStateException failure) {
                if (!listing) throw failure;
                payload = "[Unreadable dead-letter payload]";
            }
        }
        return new DlqEntry(
                id.toString(),
                rs.getString("kafka_key"),
                rs.getString("message_type"),
                rs.getString("original_topic"),
                rs.getString("reason"),
                payload,
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant());
    }
}
