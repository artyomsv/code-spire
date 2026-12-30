package dev.codespire.orchestrator.dlq;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** Replace V210 legacy values after Flyway and before the scheduler and messaging start. */
@ApplicationScoped
class DlqPayloadMigration {
    private static final int PRIORITY = Interceptor.Priority.PLATFORM_BEFORE - 5;
    private static final int BATCH_SIZE = 100;

    @Inject DataSource dataSource;
    @Inject DlqPayloads payloads;

    void onStart(@Observes @Priority(PRIORITY) StartupEvent started) {
        migrate(BATCH_SIZE);
    }

    // Old consumers may commit plaintext after startup during a rolling update.
    @Scheduled(every = "${spire.dlq-sweep-interval:1m}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void sweepLateWrites() {
        migrate(BATCH_SIZE);
    }

    void migrate(int batchSize) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            migrate(connection, batchSize);
        } catch (SQLException | RuntimeException failure) {
            // Even a database diagnostic can contain a complete failing row.
            throw new IllegalStateException("Dead-letter encryption incomplete. "
                    + DlqStorageFailure.describe(failure));
        }
    }

    private void migrate(Connection connection, int batchSize) throws SQLException {
        try {
            while (replaceBatch(connection, batchSize) > 0) {
                connection.commit();
            }
            // The empty locking query verifies completion. Later inserts belong to the next sweep.
            connection.commit();
        } catch (SQLException | RuntimeException failure) {
            connection.rollback();
            throw failure;
        }
    }

    // Wait for concurrent starters in UUID order. Skipping a locked row could leave plaintext behind.
    private int replaceBatch(Connection connection, int limit) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT id, message_type, payload FROM dlq_entry WHERE payload_encrypted IS FALSE
                ORDER BY id LIMIT ? FOR UPDATE
                """);
             PreparedStatement update = connection.prepareStatement("""
                UPDATE dlq_entry SET payload = ?, review_id = ?, thread_ref = ?, comment_id = ?,
                                     payload_encrypted = TRUE
                WHERE id = ? AND payload_encrypted IS FALSE
                """)) {
            select.setInt(1, limit);
            try (ResultSet rows = select.executeQuery()) {
                return replaceRows(rows, update);
            }
        }
    }

    private int replaceRows(ResultSet rows, PreparedStatement update) throws SQLException {
        int count = 0;
        while (rows.next()) {
            UUID id = rows.getObject("id", UUID.class);
            try {
                replace(id, rows, update);
            } catch (SQLException | RuntimeException failure) {
                throw new DlqStorageFailure("Failed to migrate dead-letter entry", id, failure);
            }
            count++;
        }
        return count;
    }

    private void replace(UUID id, ResultSet row, PreparedStatement update) throws SQLException {
        DlqPayloads.Sealed sealed = payloads.sealLegacy(id, row.getString("message_type"), row.getString("payload"));
        update.setString(1, sealed.ciphertext());
        update.setString(2, sealed.reviewId());
        update.setString(3, sealed.threadRef());
        update.setString(4, sealed.commentId());
        update.setObject(5, id);
        if (update.executeUpdate() != 1) {
            throw new IllegalStateException("Dead-letter replacement failed");
        }
    }
}
