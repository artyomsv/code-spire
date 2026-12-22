package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.ws.ReviewChangeNotices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Keeps whether a waiting run's pull request conflicts with its base (V158, artyomsv/code-spire#664). The wait's own
 * reads find it, so the factory's review step, which looks at every item each few seconds, asks this database and not
 * the forge. A read that does not know keeps the last answer. A failed write is logged and the wait goes on: the next
 * read writes it again.
 */
@ApplicationScoped
public class ChecksConflicts {

    private static final Logger LOG = Logger.getLogger(ChecksConflicts.class);
    private static final String STORE = "UPDATE review_checks_wait SET conflicting = ?"
            + " WHERE review_id = ? AND round = ? AND state = 'waiting' AND conflicting IS DISTINCT FROM ?";

    @Inject
    DataSource dataSource;

    @Inject
    ReviewChangeNotices notices;

    /** @param merge what the read said, or null when it does not know */
    public void record(ChecksWait.Run run, MergeState merge) {
        if (merge == null) return;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(STORE)) {
            statement.setBoolean(1, merge.conflicts());
            statement.setString(2, run.reviewId());
            statement.setInt(3, run.round());
            statement.setBoolean(4, merge.conflicts());
            if (statement.executeUpdate() == 1) notices.changed(run.reviewId());
        } catch (SQLException failure) {
            LOG.warnf(failure, "review %s: whether its pull request conflicts could not be stored; the next read tries"
                    + " again", run.reviewId());
        }
    }
}
