package dev.codespire.orchestrator.review.checks;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * Marks a waiting round whose pull request a read found merged or closed (V193, artyomsv/code-spire#777). Its close is
 * on the way, so {@link ChecksWaitStore#claim} refuses the round while the mark is set, in every orchestrator and after
 * a restart. The mark is the time that read began. Only a read that began later and found the pull request open removes
 * it. All times are from the database ({@link #now}), so two orchestrators compare times of one clock.
 */
@ApplicationScoped
public class ChecksWaitEnds {

    private static final String RUN = " WHERE review_id = ? AND round = ? AND state = 'waiting'";
    /** GREATEST ignores a NULL: an older read never moves the mark back. */
    private static final String ENDED =
            "UPDATE review_checks_wait SET ended_read_at = GREATEST(ended_read_at, ?)" + RUN;
    private static final String OPEN =
            "UPDATE review_checks_wait SET ended_read_at = NULL" + RUN + " AND ended_read_at < ?";

    @Inject
    DataSource dataSource;

    /** The time to give to {@link #ended} and {@link #open}: ask for it before the forge is asked. */
    public Instant now() {
        // Not now(): that is the time the transaction began.
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT clock_timestamp()");
             ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getTimestamp(1).toInstant();
        } catch (SQLException failure) {
            throw new IllegalStateException("The time of the database could not be read", failure);
        }
    }

    /** A read that began at {@code began} found the pull request merged or closed. */
    public void ended(ChecksWait.Run run, Instant began) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(ENDED)) {
            statement.setTimestamp(1, Timestamp.from(began));
            statement.setString(2, run.reviewId());
            statement.setInt(3, run.round());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw notStored(run, failure);
        }
    }

    /** A read that began at {@code began} found the pull request open. */
    public void open(ChecksWait.Run run, Instant began) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(OPEN)) {
            statement.setString(1, run.reviewId());
            statement.setInt(2, run.round());
            statement.setTimestamp(3, Timestamp.from(began));
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw notStored(run, failure);
        }
    }

    private static IllegalStateException notStored(ChecksWait.Run run, SQLException failure) {
        return new IllegalStateException("Could not store whether the pull request of " + run.reviewId() + " ended",
                failure);
    }
}
