package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The skipped runs of {@code review_checks_wait} read again, and their revivals (V135, ADR-047 amended 2026-12-10).
 * A skipped run whose checks read green is claimed {@code reviving} in one compare-and-set on its round and stage, so
 * only one resolver revives it, and the claim is the recoverable intent the sweep finishes after a crash. Each query
 * names its states as literals, so the partial indexes of V135 serve it.
 */
@ApplicationScoped
public class ChecksRecheckStore {

    private static final Logger LOG = Logger.getLogger(ChecksRecheckStore.class);
    private static final String COLUMNS =
            "review_id, repository_id, head_commit, round, untrusted, waiting_since, state, failed_checks";
    private static final String RUN = " WHERE review_id = ? AND round = ?";

    @Inject
    DataSource dataSource;

    /** Whether skipped runs are read again, how often and for how long (Settings → General, "Automatic restart"). */
    @Inject
    AutomaticRestartSettings settings;

    /** The skipped runs on {@code head} in the repository: what a check webhook reads again. */
    public List<ChecksWait> skippedOn(UUID repositoryId, String head) {
        return query("SELECT " + COLUMNS + " FROM review_checks_wait WHERE repository_id = ? AND head_commit = ?"
                + " AND state = 'skipped'", statement -> {
            statement.setObject(1, repositoryId);
            statement.setString(2, head);
        });
    }

    /**
     * Claims up to {@code limit} due rows, pushing each one's next read ahead in the same statement so overlapping
     * sweeps or replicas never take one row at once: skipped runs whose wait began within the settings' window, every
     * interval of theirs, and revivals left unfinished. While the switch for skipped reviews is off, or the settings
     * cannot be read, only unfinished revivals. Empty on a database failure: the rows stay due for the next sweep.
     */
    public List<ChecksWait> claimDue(int limit) {
        boolean readsSkipped = settings.current().filter(AutomaticRestart::skipped).isPresent();
        AutomaticRestart values = settings.orDefault();
        try {
            return query("UPDATE review_checks_wait SET next_read_at = now() + make_interval(secs => ?)"
                    + " WHERE review_id IN (SELECT review_id FROM review_checks_wait"
                    + " WHERE state IN ('skipped', 'reviving') AND next_read_at <= now()"
                    + " AND (state = 'reviving' OR (? AND waiting_since > now() - make_interval(secs => ?)))"
                    + " ORDER BY next_read_at LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING " + COLUMNS, statement -> {
                statement.setDouble(1, values.interval().toSeconds());
                statement.setBoolean(2, readsSkipped);
                statement.setDouble(3, values.window().toSeconds());
                statement.setInt(4, limit);
            });
        } catch (IllegalStateException failure) {
            LOG.warnf(failure, "Could not claim the due check rechecks; the next sweep tries again");
            return List.of();
        }
    }

    /**
     * Claims the skipped run for revival; true for exactly one caller. Its next read is a sweep interval out, so the
     * claimant finishes first and the sweep only recovers a revival its claimant left.
     */
    public boolean claimRevival(ChecksWait skipped) {
        return move(skipped, Stage.SKIPPED, Stage.REVIVING, ChecksWaitDecision.SWEEP.toSeconds());
    }

    /**
     * {@link #claimRevival} in the caller's transaction, for a caller that decides under its own locks. After the commit it
     * finishes with {@link #reviving}; the sweep does it for a caller that stopped.
     */
    static boolean claimRevival(Connection c, ChecksWait.Run run) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE review_checks_wait SET state = 'reviving', revival_waits = NULL,"
                + " next_read_at = now() + make_interval(secs => ?)" + RUN + " AND head_commit = ? AND state = 'skipped'")) {
            ps.setDouble(1, ChecksWaitDecision.SWEEP.toSeconds());
            ps.setString(2, run.reviewId());
            ps.setInt(3, run.round());
            ps.setString(4, run.head());
            return ps.executeUpdate() == 1;
        }
    }

    /** The claimed revival of the run, or empty when somebody finished it. */
    Optional<ChecksWait> reviving(ChecksWait.Run run) {
        return query("SELECT " + COLUMNS + " FROM review_checks_wait" + RUN + " AND state = 'reviving'", statement -> {
            statement.setString(1, run.reviewId());
            statement.setInt(2, run.round());
        }).stream().findFirst();
    }

    /** Fixes how the claimed revival's round starts, before the aggregate is asked: what its recovery uses. */
    public void recordStartMode(ChecksWait reviving, boolean waits) {
        update("UPDATE review_checks_wait SET revival_waits = ?" + RUN + " AND state = 'reviving'", statement -> {
            statement.setBoolean(1, waits);
            statement.setString(2, reviving.reviewId());
            statement.setInt(3, reviving.round());
        });
    }

    /** How the claimed revival's round starts (true: it waits for its checks), or empty before it was fixed. */
    public Optional<Boolean> startModeOf(ChecksWait reviving) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT revival_waits FROM review_checks_wait" + RUN + " AND state = 'reviving'")) {
            statement.setString(1, reviving.reviewId());
            statement.setInt(2, reviving.round());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                boolean waits = rows.getBoolean(1);
                return rows.wasNull() ? Optional.empty() : Optional.of(waits);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Check recheck read failed", failure);
        }
    }

    /** A revival that admitted nothing (refused, or the review moved on) leaves the run skipped, read again later. */
    public void restoreSkipped(ChecksWait reviving) {
        move(reviving, Stage.REVIVING, Stage.SKIPPED, settings.orDefault().interval().toSeconds());
    }

    /** A shorter interval was saved: no skipped run waits longer than it for its next read. */
    public void bringForward(Duration interval) {
        update("UPDATE review_checks_wait SET next_read_at = now() + make_interval(secs => ?)"
                + " WHERE state = 'skipped' AND next_read_at > now() + make_interval(secs => ?)", statement -> {
            statement.setDouble(1, interval.toSeconds());
            statement.setDouble(2, interval.toSeconds());
        });
    }

    /** A revival whose round started at once is complete. */
    public void finishRevival(ChecksWait reviving) {
        move(reviving, Stage.REVIVING, Stage.REVIVED, 0);
    }

    private boolean move(ChecksWait run, Stage from, Stage to, double nextReadInSeconds) {
        return update("UPDATE review_checks_wait SET state = ?, revival_waits = NULL,"
                + " next_read_at = now() + make_interval(secs => ?)" + RUN
                + " AND state = ?", statement -> {
            statement.setString(1, to.stored());
            statement.setDouble(2, nextReadInSeconds);
            statement.setString(3, run.reviewId());
            statement.setInt(4, run.round());
            statement.setString(5, from.stored());
        }) == 1;
    }

    private int update(String sql, Binder binder) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("Check recheck write failed", failure);
        }
    }

    private List<ChecksWait> query(String sql, Binder binder) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            List<ChecksWait> rows = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) rows.add(rowOf(result));
            }
            return rows;
        } catch (SQLException failure) {
            throw new IllegalStateException("Check recheck read failed", failure);
        }
    }

    private static ChecksWait rowOf(ResultSet rows) throws SQLException {
        return new ChecksWait(rows.getString("review_id"), rows.getObject("repository_id", UUID.class),
                rows.getString("head_commit"), rows.getInt("round"), rows.getBoolean("untrusted"),
                rows.getTimestamp("waiting_since").toInstant(), Stage.valueOf(rows.getString("state")
                .toUpperCase(java.util.Locale.ROOT)), rows.getString("failed_checks"));
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }
}
