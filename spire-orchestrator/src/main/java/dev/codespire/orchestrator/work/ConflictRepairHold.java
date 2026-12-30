package dev.codespire.orchestrator.work;

import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.BooleanSupplier;

/**
 * Keeps a review of a head from starting while the factory merges the base into that head: the repair pushes a new head,
 * so the review would be paid for nothing (artyomsv/code-spire#664). Only the batch that builds on this very head holds
 * it. A batch that pushed this head still waits for its review, so it must not hold it.
 */
@ApplicationScoped
public class ConflictRepairHold {

    private static final String REPAIRING = "SELECT 1 FROM work_review_fix WHERE review_id = ? AND reviewed_head = ?"
            + " AND state = 'fixing' AND base_tip IS NOT NULL";

    @Inject
    DataSource dataSource;

    /**
     * Runs {@code claim}, the start's own claim, unless the head is under repair. Both happen in one transaction under
     * the lock a repair takes before it reads the wait, so either the start sees the repair or the repair finds the wait
     * claimed. The lock is gone when this returns: the review is sent after it.
     *
     * @return what the claim answered; false for a held head
     */
    public boolean unlessRepairing(String reviewId, String head, BooleanSupplier claim) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection connection = dataSource.getConnection()) {
                WorkReviewFixRows.lock(connection, reviewId);
                return !repairing(connection, reviewId, head) && claim.getAsBoolean();
            }
        });
    }

    private static boolean repairing(Connection connection, String reviewId, String head) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(REPAIRING)) {
            statement.setString(1, reviewId);
            statement.setString(2, head);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }
}
