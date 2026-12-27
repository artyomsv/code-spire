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
    /** Locks the wait whatever it answers: a conflict another read finds now waits for the caller's claim. */
    private static final String HOLDS_START = "SELECT COALESCE(conflicting AND conflicting_since > now()"
            + " - make_interval(secs => ?), false) FROM review_checks_wait WHERE review_id = ? AND round = ?"
            + " AND state = 'waiting' FOR UPDATE";
    private static final String ASK_AGAIN = """
            UPDATE review_checks_wait SET merge_unknown_since = COALESCE(merge_unknown_since, now()),
                   next_read_at = LEAST(next_read_at, now() + make_interval(secs => ?))
             WHERE review_id = ? AND round = ? AND state = 'waiting'
               AND (merge_unknown_since IS NULL OR merge_unknown_since > now() - make_interval(secs => ?))""";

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
     * Whether this round's first conflict was found within {@link ChecksWaitDecision#CONFLICT_GRACE}. Called in the
     * transaction that claims the start, which then holds the wait's row until the claim commits. A failed read fails
     * the claim, and the sweep tries again.
     */
    public boolean holdsStart(ChecksWait.Run run) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(HOLDS_START)) {
            statement.setDouble(1, ChecksWaitDecision.CONFLICT_GRACE.toSeconds());
            statement.setString(2, run.reviewId());
            statement.setInt(3, run.round());
            return answersTrue(statement);
        } catch (SQLException failure) {
            throw new IllegalStateException("Check wait read failed", failure);
        }
    }

    /**
     * Brings the next read of a run forward because the forge does not know yet whether it conflicts; false once that
     * has gone on for {@link ChecksWaitDecision#MERGE_GRACE}, or when it could not be stored: the review then starts
     * without the answer.
     */
    public boolean askAgainSoon(ChecksWait.Run run) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(ASK_AGAIN)) {
            statement.setDouble(1, ChecksWaitDecision.MERGE_RETRY.toSeconds());
            statement.setString(2, run.reviewId());
            statement.setInt(3, run.round());
            statement.setDouble(4, ChecksWaitDecision.MERGE_GRACE.toSeconds());
            return statement.executeUpdate() == 1;
        } catch (SQLException failure) {
            LOG.warnf(failure, "review %s: its next read could not be brought forward", run.reviewId());
            return false;
        }
    }

    private static boolean answersTrue(PreparedStatement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery()) {
            return rows.next() && rows.getBoolean(1);
        }
    }
}
