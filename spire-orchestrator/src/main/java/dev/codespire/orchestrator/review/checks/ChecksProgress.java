package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.readmodel.CheckCounts;
import dev.codespire.orchestrator.ws.ReviewChangeNotices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;

/**
 * Keeps the check counts a run's last read gave (V140), and the set they cover (V151), for the badge on the Reviews
 * list. Null counts are unknown and stored as such, with no set. A change tells the open lists; it does not move the review's {@code updated_at}, so a row keeps its
 * place while its checks finish one by one.
 *
 * <p>Display only, so a failed write is logged and the wait goes on: it must never stop a start or a skip.
 */
@ApplicationScoped
public class ChecksProgress {

    private static final Logger LOG = Logger.getLogger(ChecksProgress.class);
    private static final String[] WAITING = {"waiting"};
    private static final String[] SKIPPED = {"skipping", "skipped"};
    private static final String STORE = """
            UPDATE review_checks_wait w SET checks_done = n.done, checks_failed = n.failed, checks_total = n.total,
                   checks_scope = n.scope
              FROM (SELECT CAST(? AS int) AS done, CAST(? AS int) AS failed, CAST(? AS int) AS total,
                           CAST(? AS text) AS scope) n
             WHERE w.review_id = ? AND w.round = ? AND w.state = ANY(?)
               AND (w.checks_done, w.checks_failed, w.checks_total, w.checks_scope)
                   IS DISTINCT FROM (n.done, n.failed, n.total, n.scope)
            """;

    @Inject
    DataSource dataSource;

    @Inject
    ReviewChangeNotices notices;

    /** The counts of a run that goes on waiting. Nothing once the run is claimed: an old read never undoes a skip's. */
    public void waiting(ChecksWait.Run run, CheckCounts counts) {
        record(run, counts, WAITING);
    }

    /** The counts of the read that skipped the run. */
    public void skipped(ChecksWait.Run run, CheckCounts counts) {
        record(run, counts, SKIPPED);
    }

    private void record(ChecksWait.Run run, CheckCounts counts, String[] states) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(STORE)) {
            setCount(statement, 1, counts == null ? null : counts.done());
            setCount(statement, 2, counts == null ? null : counts.failed());
            setCount(statement, 3, counts == null ? null : counts.total());
            statement.setString(4, counts == null || counts.scope() == null ? null : counts.scope().name());
            statement.setString(5, run.reviewId());
            statement.setInt(6, run.round());
            statement.setArray(7, connection.createArrayOf("text", states));
            if (statement.executeUpdate() == 1) notices.changed(run.reviewId());
        } catch (SQLException failure) {
            LOG.warnf(failure, "review %s: its check counts could not be stored; the list may show old ones",
                    run.reviewId());
        }
    }

    private static void setCount(PreparedStatement statement, int index, Integer count) throws SQLException {
        if (count == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, count);
        }
    }
}
