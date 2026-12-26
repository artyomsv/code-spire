package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Who uses a held build's kept work, read inside a claim's own transaction (artyomsv/code-spire#667). Every claim that
 * starts such a use takes {@link #lock} first, so of two claims the later one sees the earlier one's row.
 */
final class HeldBuildRows {
    /**
     * A check whose owner gave no sign of life for the seconds of its one parameter. A row of an older worker names no
     * owner and is judged by its age.
     */
    static final String OWNER_IS_SILENT = "COALESCE(owner_seen_at, created_at) < now() - make_interval(secs => ?)";

    /**
     * No worker has this row's run in hand: it has no lease, one that was preserved, or one that no worker kept alive since
     * the time of its one parameter. For an update of {@code runworker.work_run}.
     */
    static final String NO_LIVE_OWNER = """
            NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.preserved_at IS NULL
                AND l.heartbeat_at >= ?)
            """;

    /**
     * How many stale times a check may be silent and still count as in use. A worker with the build lane on ends a silent
     * check within seconds after the first one, so a check that is silent for so long has nobody that ends it.
     */
    static final int NOBODY_ENDS_IT = 12;

    /** A result of a row of {@code runworker.work_run} that the broker has not taken. */
    static final String UNSENT =
            "(ready_result IS NOT NULL AND ready_sent_at IS NULL OR final_result IS NOT NULL AND final_sent_at IS NULL)";

    /** The arm that holds the build of a row of {@code runworker.work_verify}; NULL when no arm does. */
    static final String CHECKED_BUILD_HELD_BY =
            "(SELECT r.held_by FROM runworker.work_run r WHERE r.run_id=work_verify.run_id)";

    /** The time of its one parameter, moved back to {@link #NOBODY_ENDS_IT} stale times ago. */
    static final String LONG_AGO = "now() - (now() - CAST(? AS timestamptz)) * " + NOBODY_ENDS_IT;

    /**
     * Nothing of this row changed for {@link #NOBODY_ENDS_IT} stale times, and no worker kept its lease alive in that time.
     * Then a worker of another host may write its end: its own host does not come any more. Two parameters, both the time
     * before which a worker is silent. For an update of {@code runworker.work_run}.
     */
    static final String LONG_SILENT = """
            (updated_at < %1$s
                AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s))
            """.formatted(LONG_AGO);

    /**
     * Whether a worker may call a build abandoned that is still being made. Only a worker of its host can stop what is left of
     * it, so one of another host waits until it is {@link #LONG_SILENT}. After that nobody comes any more, and its item waits
     * for an answer. Four parameters: the time before which a worker is silent, that of {@link HeldHosts#IS_HERE}, and that
     * time twice. For an update of {@code runworker.work_run}.
     */
    static final String MAY_BE_ABANDONED =
            NO_LIVE_OWNER + " AND (held_by IS NULL OR " + HeldHosts.IS_HERE + " OR " + LONG_SILENT + ")\n";

    /**
     * One build on one host: by the name of the host, and then by what its daemon calls itself. The second one is for two workers
     * that have two names on one daemon, and the first one also counts when only one of two could ask the daemon. Always in this
     * order. Without an answer of the daemon the second one is null, and locks nothing. Four parameters: the name and the run,
     * {@link RunHost#daemon} and the run.
     */
    private static final String ON_ONE_HOST = """
            SELECT %1$s(hashtextextended('held-build-on:' || ? || ' ' || ?, 0)),
                %1$s(hashtextextended('held-build-in:' || ? || ' ' || ?, 0))
            """;

    private static final String SHARED_HERE = ON_ONE_HOST.formatted("pg_advisory_xact_lock_shared");

    private static final String ALONE_HERE = ON_ONE_HOST.formatted("pg_advisory_xact_lock");

    private HeldBuildRows() {
    }

    /**
     * Taken before a claim reads or writes a row. Nothing else is asked for while it is held but the locks of rows. The prefix
     * keeps it apart from the orchestrator's own locks in the same database.
     */
    static void lock(Connection claim, String heldRunId) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended('held-build:' || ?, 0))")) {
            ps.setString(1, heldRunId);
            ps.executeQuery().close();
        }
    }

    /**
     * For a claim that begins to use the build on this host. Before {@link #lock}, never after it, or a user and a removal here
     * could wait for each other. Users share it. Only a removal on this host has it alone.
     */
    static void lockHere(Connection claim, RunHost host, String heldRunId) throws SQLException {
        if (hasOwnRemovals(host)) {
            onHost(claim, SHARED_HERE, host, heldRunId);
        }
    }

    /** {@link #lockHere} and {@link #lock}, for a claim that does not count the time of both together. */
    static void lockForUse(Connection claim, RunHost host, String heldRunId) throws SQLException {
        lockHere(claim, host, heldRunId);
        lock(claim, heldRunId);
    }

    /**
     * For a removal on this host, which holds it while the runtime works: that can take minutes, or for ever. So on an arm whose
     * hosts share their builds it keeps out the users of this host only, and no other host waits for the runtime of this one.
     */
    static void lockForRemoval(Connection removal, RunHost host, String heldRunId) throws SQLException {
        if (hasOwnRemovals(host)) {
            lockAlone(removal, host, heldRunId);
        } else {
            lock(removal, heldRunId);
        }
    }

    static void lockAlone(Connection removal, RunHost host, String heldRunId) throws SQLException {
        onHost(removal, ALONE_HERE, host, heldRunId);
    }

    /** Where each unit is known by its one host alone, one lock is enough. */
    private static boolean hasOwnRemovals(RunHost host) {
        return host.armOfDropped() != null;
    }

    private static void onHost(Connection c, String lock, RunHost host, String heldRunId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(lock)) {
            ps.setString(1, host.id());
            ps.setString(2, heldRunId);
            ps.setString(3, host.daemon());
            ps.setString(4, heldRunId);
            ps.executeQuery().close();
        }
    }

    /** Each lock that this transaction asks for from now on is waited for this long, then SQL state 55P03. */
    static void limitLockWaits(Connection claim, Duration wait) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement("SELECT set_config('lock_timeout', ?, true)")) {
            ps.setString(1, Math.max(1, wait.toMillis()) + "ms"); // Zero would mean: no limit.
            ps.executeQuery().close();
        }
    }

    /**
     * The checks of this held build that run, or that may have left something in the runtime. One on another host is not among
     * them: it reads the build from its store, so it is in nobody's way, and this host could not end it. A check of an older
     * worker names no host.
     */
    static List<UUID> owedChecks(Connection c, RunHost host, String heldRunId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT attempt_id FROM runworker.work_verify WHERE run_id=? AND cleaned_at IS NULL
                    AND (ran_on IS NULL OR ran_on=?) ORDER BY created_at
                """)) {
            ps.setString(1, heldRunId);
            ps.setString(2, host.id());
            return attempts(ps);
        }
    }

    /**
     * Whether a living worker runs a check of this build, under whatever name of its host. {@link #owedChecks} leaves out one of
     * another name, and that one can be on this daemon too, with no container yet that would show it.
     */
    static boolean isBeingChecked(Connection c, String heldRunId, long staleAfterSeconds) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_verify WHERE run_id=? AND state='running' AND NOT (" + OWNER_IS_SILENT + ")")) {
            ps.setString(1, heldRunId);
            ps.setDouble(2, staleAfterSeconds);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private static List<UUID> attempts(PreparedStatement query) throws SQLException {
        List<UUID> attempts = new ArrayList<>();
        try (ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                attempts.add(rows.getObject(1, UUID.class));
            }
        }
        return List.copyOf(attempts);
    }

    /**
     * Whether a check may start: the build waits, and no other build starts from it. A run that this database does not
     * know has nothing to protect, and the check itself answers that its checkpoint is missing.
     */
    static boolean mayBeChecked(Connection c, String heldRunId) throws SQLException {
        return !exists(c, "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state<>'ready'", heldRunId)
                && !hasSuccessor(c, heldRunId);
    }

    /**
     * Whether this worker still has something to say about a run: a stored result that the broker has not taken, a permit
     * that went back, or the end of a publication that it claimed. A publisher may have pushed before anybody recorded it.
     * Its recovery takes that publication back within seconds, also when it failed before a publisher was started, unless
     * another worker took it over.
     */
    static boolean isUnsent(Connection c, String runId, String ownerId) throws SQLException {
        return isPublishedBy(c, runId, ownerId)
                || exists(c, "SELECT 1 FROM runworker.work_run WHERE run_id=? AND " + UNSENT, runId)
                || exists(c, "SELECT 1 FROM runworker.work_publication_declined WHERE run_id=? AND reported_at IS NULL", runId);
    }

    private static boolean isPublishedBy(Connection c, String runId, String ownerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='publishing'
                    AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id<>?)
                """)) {
            ps.setString(1, runId);
            ps.setString(2, ownerId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /** Whether the build waits. A run that this database does not know does not. */
    static boolean isReady(Connection c, String heldRunId) throws SQLException {
        return exists(c, "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='ready'", heldRunId);
    }

    /**
     * Whether a new build may not start from this one: it is being pushed, its disk waits to be removed, or another build
     * starts from it.
     */
    static boolean isTaken(Connection c, String heldRunId) throws SQLException {
        return exists(c, "SELECT 1 FROM runworker.work_run WHERE run_id=? AND (state='publishing' OR release_pending)", heldRunId)
                || hasSuccessor(c, heldRunId);
    }

    /** A successor counts when it is ready too: its row says so before the build it replaces is retired. */
    static boolean hasSuccessor(Connection c, String heldRunId) throws SQLException {
        return exists(c, "SELECT 1 FROM runworker.work_run WHERE start_from_run_id=? AND state IN ('building','ready')",
                heldRunId);
    }

    /**
     * Whether somebody checks or publishes the build now, in any worker. A publication counts whatever its lease says: its
     * publisher may still push, and only the recovery, which waits for its end, takes it back. A check whose owner is silent
     * counts too, because the recovery takes it over and answers for it, but not for ever ({@link #NOBODY_ENDS_IT}). The
     * caller holds {@link #lock}.
     */
    static boolean isInUse(Connection c, String heldRunId, Duration staleAfter) throws SQLException {
        double seconds = staleAfter.toMillis() / 1000.0;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM runworker.work_verify WHERE run_id=? AND state='running' AND NOT (%s)
                UNION ALL
                SELECT 1 FROM runworker.run_lease WHERE run_id=? AND preserved_at IS NULL
                    AND heartbeat_at >= now() - make_interval(secs => ?)
                UNION ALL
                SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='publishing'
                """.formatted(OWNER_IS_SILENT))) {
            ps.setString(1, heldRunId);
            ps.setDouble(2, seconds * NOBODY_ENDS_IT);
            ps.setString(3, heldRunId);
            ps.setDouble(4, seconds);
            ps.setString(5, heldRunId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private static boolean exists(Connection c, String query, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(query)) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }
}
