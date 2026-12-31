package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.Failure;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The restarts of failed reviews (V139 {@code review_restart}), one row per review. A row is replaced only by a later
 * round's, and every move names the round and the state it was observed in, so a late caller never touches a newer
 * failure's restart and two sweeps never start one twice.
 */
@ApplicationScoped
public class ReviewRestartStore {

    private static final Logger LOG = Logger.getLogger(ReviewRestartStore.class);

    /** How long a claimed restart is left to its claimant before the sweep finishes it. */
    static final Duration CLAIM_LEASE = Duration.ofMinutes(5);

    private static final String COLUMNS = "review_id, head_commit, round, number, series_since, due_at, state";
    private static final String RUN = " WHERE review_id = ? AND round = ? AND state = ?";

    @Inject
    DataSource dataSource;

    /** The review's last restart, whatever its state. */
    public Optional<ReviewRestart> find(String reviewId) {
        return query("SELECT " + COLUMNS + " FROM review_restart WHERE review_id = ?",
                statement -> statement.setString(1, reviewId)).stream().findFirst();
    }

    /** Records a failed round's restart, replacing an earlier round's; a row of the same or a later round is kept. */
    public boolean schedule(ReviewRestart restart) {
        return update(UPSERT, parameters(restart, null)) == 1;
    }

    /** Records that a failed round is not restarted, and why, replacing an earlier round's row. */
    public void scheduleEnded(ReviewRestart restart, EndReason reason) {
        update(UPSERT, parameters(restart, reason));
    }

    /** Only the transaction that writes the pending row may spend this head's allowance. */
    public boolean scheduleSafety(ReviewRestart restart) {
        try (Connection connection = dataSource.getConnection()) {
            return scheduleSafety(connection, restart);
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not schedule the safety restart for review " + restart.reviewId()
                    + " round " + restart.round() + ". Check the stored restart before retrying.", failure);
        }
    }

    private static boolean scheduleSafety(Connection connection, ReviewRestart restart) throws SQLException {
        connection.setAutoCommit(false);
        try {
            if (!claimSafety(connection, restart) || update(connection, UPSERT, parameters(restart, null)) != 1) {
                connection.rollback();
                return false;
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException failure) {
            connection.rollback();
            throw failure;
        }
    }

    private static boolean claimSafety(Connection connection, ReviewRestart restart) throws SQLException {
        return update(connection, """
                INSERT INTO review_safety_restart (review_id, head_commit, round) VALUES (?, ?, ?)
                ON CONFLICT (review_id, head_commit) DO NOTHING
                """, statement -> bindFailure(statement, restart)) == 1;
    }

    private static final String UPSERT = """
                INSERT INTO review_restart (review_id, head_commit, round, number, series_since, due_at, state, end_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (review_id) DO UPDATE SET head_commit = EXCLUDED.head_commit, round = EXCLUDED.round,
                       number = EXCLUDED.number, series_since = EXCLUDED.series_since, due_at = EXCLUDED.due_at,
                       state = EXCLUDED.state, end_reason = EXCLUDED.end_reason, starts_waiting = NULL
                 WHERE review_restart.round < EXCLUDED.round
                """;

    private static Binder parameters(ReviewRestart restart, EndReason ended) {
        return statement -> bindRestart(statement, restart, ended);
    }

    private static void bindFailure(PreparedStatement statement, ReviewRestart restart) throws SQLException {
        statement.setString(1, restart.reviewId());
        statement.setString(2, restart.head());
        statement.setInt(3, restart.round());
    }

    private static void bindRestart(PreparedStatement statement, ReviewRestart restart, EndReason ended)
            throws SQLException {
        bindFailure(statement, restart);
        statement.setInt(4, restart.number());
        statement.setTimestamp(5, Timestamp.from(restart.since()));
        statement.setTimestamp(6, Timestamp.from(restart.dueAt()));
        statement.setString(7, stored(ended == null ? State.SCHEDULED : State.ENDED));
        statement.setString(8, ended == null ? null : stored(ended));
    }

    /**
     * Claims up to {@code limit} due scheduled restarts, and the claimed ones a process left, as {@code starting}. Each
     * row's due time moves a lease ahead in the same statement, so overlapping sweeps or replicas never take one row at
     * once. Empty on a database failure: the rows stay due for the next sweep.
     */
    public List<ReviewRestart> claimDue(int limit) {
        return claim("('scheduled', 'starting')", limit);
    }

    /** Only the claimed restarts a process left: what is finished while nothing new may start. */
    public List<ReviewRestart> claimUnfinished(int limit) {
        return claim("('starting')", limit);
    }

    private List<ReviewRestart> claim(String states, int limit) {
        try {
            return query("UPDATE review_restart SET state = 'starting', due_at = now() + make_interval(secs => ?)"
                    + " WHERE review_id IN (SELECT review_id FROM review_restart WHERE state IN " + states
                    + " AND due_at <= now() ORDER BY due_at LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING " + COLUMNS,
                    statement -> {
                        statement.setDouble(1, CLAIM_LEASE.toSeconds());
                        statement.setInt(2, limit);
                    });
        } catch (IllegalStateException failure) {
            LOG.warnf(failure, "Could not claim the due review restarts; the next sweep tries again");
            return List.of();
        }
    }

    /** Fixes how the claimed restart's round starts, before the aggregate is asked: what its recovery uses. */
    public void recordStartMode(ReviewRestart starting, boolean waits) {
        update("UPDATE review_restart SET starts_waiting = ?" + RUN, statement -> {
            statement.setBoolean(1, waits);
            bindRun(statement, 2, starting, State.STARTING);
        });
    }

    /** How the claimed restart's round starts (true: it waits for its checks), or empty before it was fixed. */
    public Optional<Boolean> startModeOf(ReviewRestart starting) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT starts_waiting FROM review_restart" + RUN)) {
            bindRun(statement, 1, starting, State.STARTING);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                boolean waits = rows.getBoolean(1);
                return rows.wasNull() ? Optional.empty() : Optional.of(waits);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Review restart read failed", failure);
        }
    }

    /** The claimed restart may not start now: it is due again after {@code interval}, and keeps its number. */
    public void putOff(ReviewRestart starting, Duration interval) {
        update("UPDATE review_restart SET state = 'scheduled', starts_waiting = NULL,"
                + " due_at = now() + make_interval(secs => ?)" + RUN, statement -> {
            statement.setDouble(1, interval.toSeconds());
            bindRun(statement, 2, starting, State.STARTING);
        });
    }

    /** The claimed restart's round was started or recorded. */
    public void finish(ReviewRestart starting) {
        update("UPDATE review_restart SET state = 'started', starts_waiting = NULL" + RUN,
                statement -> bindRun(statement, 1, starting, State.STARTING));
    }

    /** Ends the restart as it was observed; true when this call ended it. */
    public boolean end(ReviewRestart observed, EndReason reason) {
        return update("UPDATE review_restart SET state = 'ended', end_reason = ?, starts_waiting = NULL" + RUN,
                statement -> {
                    statement.setString(1, stored(reason));
                    bindRun(statement, 2, observed, observed.state());
                }) == 1;
    }

    /** The switch for failed reviews is off: ends every scheduled restart and names their reviews. */
    public List<ReviewRestart> endScheduled(EndReason reason) {
        return query("UPDATE review_restart SET state = 'ended', end_reason = ? WHERE state = 'scheduled' RETURNING "
                + COLUMNS, statement -> statement.setString(1, stored(reason)));
    }

    /** A person re-runs the review: its series is over, and a later failure starts a new one. */
    public void forget(String reviewId) {
        update("DELETE FROM review_restart WHERE review_id = ?", statement -> statement.setString(1, reviewId));
    }

    /** A shorter interval was saved: no scheduled restart waits longer than it. */
    public void bringForward(Duration interval) {
        update("UPDATE review_restart SET due_at = now() + make_interval(secs => ?)"
                + " WHERE state = 'scheduled' AND due_at > now() + make_interval(secs => ?)", statement -> {
            statement.setDouble(1, interval.toSeconds());
            statement.setDouble(2, interval.toSeconds());
        });
    }

    /** The restart of a failed review's current round as its page shows it; empty for any other review. */
    public Optional<RestartView> viewOf(String reviewId, int maximum) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT r.state, r.number, r.due_at, r.end_reason FROM review_restart r"
                        + " JOIN review_status s ON s.review_id = r.review_id AND s.run_round = r.round"
                        + " WHERE r.review_id = ? AND lower(s.status) = 'failed' AND r.state <> 'started'")) {
            statement.setString(1, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new RestartView(rows.getString("state"), rows.getInt("number"), maximum,
                        rows.getTimestamp("due_at").toInstant(), rows.getString("end_reason"))) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Review restart read failed", failure);
        }
    }

    private static void bindRun(PreparedStatement statement, int from, ReviewRestart run, State state)
            throws SQLException {
        statement.setString(from, run.reviewId());
        statement.setInt(from + 1, run.round());
        statement.setString(from + 2, stored(state));
    }

    private static String stored(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static int update(Connection connection, String sql, Binder binder) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            return statement.executeUpdate();
        }
    }

    private int update(String sql, Binder binder) {
        try (Connection connection = dataSource.getConnection()) {
            return update(connection, sql, binder);
        } catch (SQLException failure) {
            throw new IllegalStateException("Review restart write failed", failure);
        }
    }

    private List<ReviewRestart> query(String sql, Binder binder) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            List<ReviewRestart> restarts = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) restarts.add(rowOf(rows));
            }
            return restarts;
        } catch (SQLException failure) {
            throw new IllegalStateException("Review restart read failed", failure);
        }
    }

    private static ReviewRestart rowOf(ResultSet rows) throws SQLException {
        return new ReviewRestart(new Failure(rows.getString("review_id"), rows.getString("head_commit"),
                rows.getInt("round")), rows.getInt("number"), rows.getTimestamp("series_since").toInstant(),
                rows.getTimestamp("due_at").toInstant(),
                State.valueOf(rows.getString("state").toUpperCase(Locale.ROOT)));
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }
}
