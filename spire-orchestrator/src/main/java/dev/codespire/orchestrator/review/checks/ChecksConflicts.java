package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.ws.ReviewChangeNotices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * Keeps whether a waiting run's pull request conflicts with its base (V158, artyomsv/code-spire#664). The wait's own
 * reads find it, so the factory's review step, which looks at every item each few seconds, asks this database and not
 * the forge. A read that does not know keeps the last answer. A failed write is logged and the wait goes on: the next
 * read writes it again.
 */
@ApplicationScoped
public class ChecksConflicts {

    private static final Logger LOG = Logger.getLogger(ChecksConflicts.class);
    /**
     * Two reads of one round can overlap, a webhook's and the sweep's, so the one that asked the forge last wins, even
     * when it repeats the stored value. The first conflict of the round is dated once and never again.
     */
    private static final String STORE = """
            UPDATE review_checks_wait w
               SET conflicting = ?, conflict_read_at = ?,
                   conflicting_since = CASE WHEN ? THEN COALESCE(w.conflicting_since, now()) ELSE w.conflicting_since END
              FROM (SELECT review_id, conflicting FROM review_checks_wait
                     WHERE review_id = ? AND round = ? AND state = 'waiting' FOR UPDATE) old
             WHERE w.review_id = old.review_id AND (w.conflict_read_at IS NULL OR w.conflict_read_at < ?)
            RETURNING w.conflicting IS DISTINCT FROM old.conflicting""";
    private static final String JUST_FOUND = "SELECT 1 FROM review_checks_wait WHERE review_id = ? AND round = ?"
            + " AND state = 'waiting' AND conflicting AND conflicting_since > now() - make_interval(secs => ?)";

    @Inject
    DataSource dataSource;

    @Inject
    ReviewChangeNotices notices;

    /**
     * @param merge   what the read said, or null when it does not know
     * @param askedAt when that read asked the forge
     */
    public void record(ChecksWait.Run run, MergeState merge, Instant askedAt) {
        if (merge == null) return;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(STORE)) {
            statement.setBoolean(1, merge.conflicts());
            statement.setTimestamp(2, Timestamp.from(askedAt));
            statement.setBoolean(3, merge.conflicts());
            statement.setString(4, run.reviewId());
            statement.setInt(5, run.round());
            statement.setTimestamp(6, Timestamp.from(askedAt));
            if (answersTrue(statement)) notices.changed(run.reviewId());
        } catch (SQLException failure) {
            LOG.warnf(failure, "review %s: whether its pull request conflicts could not be stored; the next read tries"
                    + " again", run.reviewId());
        }
    }

    /**
     * Whether this round's first conflict was found within {@link ChecksWaitDecision#CONFLICT_GRACE}. A failed read
     * answers false: the wait then ends as it would without a conflict.
     */
    public boolean justFound(ChecksWait.Run run) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(JUST_FOUND)) {
            statement.setString(1, run.reviewId());
            statement.setInt(2, run.round());
            statement.setDouble(3, ChecksWaitDecision.CONFLICT_GRACE.toSeconds());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException failure) {
            LOG.warnf(failure, "review %s: when its conflict was found could not be read", run.reviewId());
            return false;
        }
    }

    private static boolean answersTrue(PreparedStatement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery()) {
            return rows.next() && rows.getBoolean(1);
        }
    }
}
