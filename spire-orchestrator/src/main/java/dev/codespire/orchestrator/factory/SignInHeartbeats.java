package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.HarnessSignInResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A sign-in's progress as its owning run worker reports it, and the rule that ends one whose owner went quiet.
 *
 * <p>Only the worker that created the unit reports, so a heartbeat means an owner is alive. Every time here is
 * the database's clock on receipt, never the worker's: two clocks would make "quiet for 90 s" a guess.
 */
@ApplicationScoped
public class SignInHeartbeats {

    private static final Logger LOG = Logger.getLogger(SignInHeartbeats.class);

    /**
     * How long an owner may stay quiet before its sign-in is ended. The worker beats every 20 s, so this is
     * four missed beats; the 30 s sweep makes the row fail 90 to 120 s after the last one.
     */
    static final Duration LOST_AFTER = Duration.ofSeconds(90);

    /**
     * This process's start. After a restart the results consumer may still be waiting for its partition or
     * working through a backlog, so every open row looks stale; staleness is counted from no earlier than this.
     */
    private static final Instant PROCESS_STARTED_AT =
            Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());

    @Inject DataSource dataSource;

    Instant processStartedAt() {
        return PROCESS_STARTED_AT;
    }

    /**
     * Stores a report. The consumer is unordered, so a step never moves backwards and its time changes only when
     * the step does; a report for a closed sign-in (a late beat after the unit ended) changes nothing. An
     * unknown step, from a newer worker, still counts as a beat from a live owner but is not stored.
     */
    public void record(HarnessSignInResult.Progress progress) {
        int rank = HarnessSignInResult.Progress.ORDER.indexOf(progress.step()) + 1;
        if (rank == 0) LOG.debugf("sign-in %s reported an unknown step %s", progress.signInId(), progress.step());
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_sign_in
                   SET heartbeat_at = greatest(heartbeat_at, now()),
                       step    = CASE WHEN ? > coalesce(array_position(?, step), 0) THEN ? ELSE step END,
                       step_at = CASE WHEN ? > coalesce(array_position(?, step), 0) THEN now() ELSE step_at END
                 WHERE id = ? AND state IN ('PENDING','PROMPTED')
                """)) {
            Array order = c.createArrayOf("text", HarnessSignInResult.Progress.ORDER.toArray());
            ps.setInt(1, rank); ps.setArray(2, order); ps.setString(3, progress.step());
            ps.setInt(4, rank); ps.setArray(5, order);
            ps.setObject(6, UUID.fromString(progress.signInId()));
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The progress of sign-in " + progress.signInId() + " could not be stored",
                    failure);
        }
    }

    /**
     * The open sign-ins whose owner has been quiet for {@link #LOST_AFTER}, counted from no earlier than
     * {@code floor}. A row with no heartbeat is never one: its worker predates progress reports, or no worker
     * has opened a unit yet, and the older rules cover both.
     */
    List<UUID> quiet(Instant floor) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM harness_sign_in WHERE " + QUIET)) {
            bindQuiet(ps, 1, floor);
            List<UUID> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rs.getObject("id", UUID.class));
            }
            return rows;
        } catch (SQLException failure) {
            throw new IllegalStateException("The quiet sign-ins could not be read", failure);
        }
    }

    /**
     * Ends one quiet sign-in as {@code worker_lost}, only if it is still quiet when the write runs: a beat that
     * landed since {@link #quiet} was read wins. Answers whether this write closed it, which is the only case in
     * which a Cancel may follow.
     */
    boolean markLost(UUID id, Instant floor) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_sign_in SET state='FAILED', reason=?, updated_at=now()
                 WHERE id=? AND\s""" + QUIET + " RETURNING id")) {
            ps.setString(1, HarnessSignInResult.Failed.WORKER_LOST);
            ps.setObject(2, id);
            bindQuiet(ps, 3, floor);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException failure) {
            throw new IllegalStateException("Sign-in " + id + " could not be ended as worker_lost", failure);
        }
    }

    /** A sign-in still waiting for a worker, and whether its owner beat within {@link #LOST_AFTER}. */
    record Unclaimed(UUID id, String harness, Instant requestedAt, boolean ownerBeating) {}

    /**
     * The PENDING sign-ins requested before {@code before}. A row whose owner beat recently has a unit, so the
     * re-send skips it.
     */
    List<Unclaimed> unclaimed(Instant before) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT id, harness, created_at,
                       coalesce(heartbeat_at >= now() - make_interval(secs => ?), false) AS owner_beating
                  FROM harness_sign_in
                 WHERE state='PENDING' AND created_at < ?
                """)) {
            ps.setDouble(1, LOST_AFTER.toSeconds());
            ps.setTimestamp(2, Timestamp.from(before));
            List<Unclaimed> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(new Unclaimed(rs.getObject("id", UUID.class), rs.getString("harness"),
                        rs.getTimestamp("created_at").toInstant(), rs.getBoolean("owner_beating")));
            }
            return rows;
        } catch (SQLException failure) {
            throw new IllegalStateException("The waiting sign-ins could not be read", failure);
        }
    }

    /** One guard for the read and the write, so the two can never disagree about what "quiet" is. */
    private static final String QUIET = """
            state IN ('PENDING','PROMPTED') AND heartbeat_at IS NOT NULL
               AND greatest(heartbeat_at, ?) < now() - make_interval(secs => ?)
            """;

    private static void bindQuiet(PreparedStatement ps, int first, Instant floor) throws SQLException {
        ps.setTimestamp(first, Timestamp.from(floor));
        ps.setDouble(first + 1, LOST_AFTER.toSeconds());
    }
}
