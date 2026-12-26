package dev.codespire.runworker;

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

    /**
     * Nothing of this row changed for {@link #NOBODY_ENDS_IT} stale times, and no worker kept its lease alive in that time.
     * Then a worker of another host may write its end: its own host does not come any more. Two parameters, both the time
     * before which a worker is silent. For an update of {@code runworker.work_run}.
     */
    static final String LONG_SILENT = """
            (updated_at < %1$s
                AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s))
            """.formatted("now() - (now() - CAST(? AS timestamptz)) * " + NOBODY_ENDS_IT);

    /**
     * Whether a worker may call a build abandoned that is still being made. Only a worker of its host can stop what is left of
     * it, so one of another host waits until it is {@link #LONG_SILENT}. After that nobody comes any more, and its item waits
     * for an answer. Four parameters: the time before which a worker is silent, that of {@link HeldHosts#IS_HERE}, and that
     * time twice. For an update of {@code runworker.work_run}.
     */
    static final String MAY_BE_ABANDONED =
            NO_LIVE_OWNER + " AND (held_by IS NULL OR " + HeldHosts.IS_HERE + " OR " + LONG_SILENT + ")\n";

    /**
     * For a publication whose row does not say which host claimed the permit: the asking worker's daemon may have the publisher.
     * One that reads the disk is on the host of the build, and another host would find nothing there and call it gone. Where one
     * that reads a store is, or one of a build without a host, the row does not say. One parameter: {@link RunHost#id}.
     */
    private static final String PUBLISHER_MAY_BE_HERE = "(" + HeldHosts.IS_HERE
            + " OR held_on IS NULL OR (stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))";

    /**
     * A publication that a worker may settle. Only the host that claimed its permit can see the publisher. A row that names none
     * is of an older worker: then the arm of the build decides, and one that is not {@link #PUBLISHER_MAY_BE_HERE} waits until it
     * is {@link #LONG_SILENT}. One of another host is in it only when it is {@link #LONG_SILENT}, for {@link LostPublication}, and
     * only on an arm that can publish the builds of every host. Eleven parameters: this host, its arm, the time before which a
     * worker is silent, this host, that time twice, this worker, this host, {@link RunHost#armOfDropped}, and that time twice.
     */
    private static final String MAY_BE_SETTLED =
            "((COALESCE(published_on=?,held_by=?) AND ((" + NO_LIVE_OWNER + " AND (published_on IS NOT NULL OR "
                    + PUBLISHER_MAY_BE_HERE + " OR " + LONG_SILENT + """
                    )) OR EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?)))
                OR (published_on<>? AND held_by=? AND
            """ + LONG_SILENT + "))\n";

    /**
     * What a recovery may settle: 20 builds and 20 others, so that neither hides the other. Work that a living worker has in
     * hand is not in it, or more than 20 of those would hide what a dead one left. A publication that is this worker's own is
     * in it whatever its lease says, because a failure can leave it so. {@link #unfinished} knows the parameters.
     */
    private static final String UNFINISHED = """
            (SELECT * FROM runworker.work_run WHERE state='building' AND updated_at < ? AND
            """ + MAY_BE_ABANDONED + """
             ORDER BY updated_at LIMIT 20) UNION ALL
            (SELECT * FROM runworker.work_run WHERE (state='publishing' AND
            """ + MAY_BE_SETTLED + """
                ) OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.run_claim c
                    WHERE c.run_id=work_run.run_id AND c.slot='cancel'))
                OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                    WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
             ORDER BY updated_at LIMIT 20)
            """;

    private HeldBuildRows() {
    }

    /**
     * Taken before a claim reads or writes a row, and its only advisory lock: two of them could wait for each other. The
     * prefix keeps it apart from the orchestrator's own locks in the same database.
     */
    static void lock(Connection claim, String heldRunId) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended('held-build:' || ?, 0))")) {
            ps.setString(1, heldRunId);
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

    /** @param staleBefore a sign of life from before it is of a worker that is gone */
    static PreparedStatement unfinished(Connection c, WorkRunStore asking, Instant staleBefore) throws SQLException {
        Timestamp stale = Timestamp.from(staleBefore);
        RunHost host = asking.host;
        Object[] parameters = {stale, stale, host.id(), stale, stale,
                host.id(), host.arm(), stale, host.id(), stale, stale, asking.leases.ownerId(),
                host.id(), host.armOfDropped(), stale, stale};
        PreparedStatement query = c.prepareStatement(UNFINISHED);
        for (int i = 0; i < parameters.length; i++) {
            query.setObject(i + 1, parameters[i]);
        }
        return query;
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

    /** After a give-back, once the arm has nothing more of that permit. The caller holds {@link #lock}. */
    static void forgetPermit(Connection c, String heldRunId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET permit_id=NULL WHERE run_id=? AND state='ready'")) {
            ps.setString(1, heldRunId);
            ps.executeUpdate();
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
