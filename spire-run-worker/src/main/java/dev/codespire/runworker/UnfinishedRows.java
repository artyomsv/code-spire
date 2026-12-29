package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * What a recovery may settle, and which host may say what became of a publication (artyomsv/code-spire#680). A row can get its
 * host at any moment, so a rule here is asked again by the statement that acts on it, and not only by the list.
 */
final class UnfinishedRows {

    /**
     * For a publication whose row does not say which host claimed the permit, as an older worker wrote it. One that reads the
     * disk is on the host of the build, and another host would find nothing there and call it gone. Where one that reads a
     * store is, or one of a build without a host, the row does not say. One parameter: {@link RunHost#id}.
     */
    private static final String IS_NOT_KNOWN_ELSEWHERE = "(" + HeldHosts.IS_HERE
            + " OR held_on IS NULL OR (stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))";

    /**
     * No worker has this publication in hand, and the asking one may look for its publisher: only the host that claimed the permit
     * has it. When the row does not say which one, a host that cannot have it waits until the row is
     * {@link HeldBuildRows#LONG_SILENT}. A row that names another host is left to {@link LostPublication}, however old it is, also
     * when it got that name a moment ago. Parameters: the time before which a worker is silent, those of
     * {@link #nameTheHost}, and that time twice.
     */
    static final String IS_LEFT_TO_THIS_HOST =
            HeldBuildRows.NO_LIVE_OWNER + " AND COALESCE(published_on=?," + IS_NOT_KNOWN_ELSEWHERE + " OR "
                    + HeldBuildRows.LONG_SILENT + ")";

    /** The publisher reads the disk, so it is on the host of the build. Where one that reads a store is, the build does not say. */
    static final String READS_THE_DISK = "(stored_at IS NULL OR publish_from IS NOT DISTINCT FROM 'DISK')";

    /**
     * The asking worker looked for the publisher and may say that it is gone. Only when that one was on its host: when the row
     * does not say where, another host may have it, and gets a long time to find it. Once the row names another host, its age
     * says nothing: that host is asked for ({@link LostPublication}). This worker's own lease is fresh by then, so the silence
     * is that of the row alone: neither the claim of a recovery nor a name changes {@code updated_at}. Parameters: those of
     * {@link #nameTheHost}, and the time before which a worker is silent.
     */
    static final String MAY_BE_CALLED_GONE = "COALESCE(published_on=?,(" + HeldHosts.IS_HERE + " AND " + READS_THE_DISK
            + ") OR updated_at < " + HeldBuildRows.LONG_AGO + ")";

    /**
     * A publication that a worker may take over: its own, or one that {@link #IS_LEFT_TO_THIS_HOST}. When its row names no host
     * of the permit, only a worker of the arm of the build. Never one whose row names another host: a takeover can make a
     * publisher. {@link #settling} has its parameters.
     */
    private static final String MAY_BE_TAKEN_OVER = """
            (COALESCE(published_on=?,held_by=?)
                AND (EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?) OR (
            """ + IS_LEFT_TO_THIS_HOST + ")))\n";

    /**
     * For {@link LostPublication}, which only writes an end: the row names another host and is {@link HeldBuildRows#LONG_SILENT},
     * and so is that host. Only on an arm that can publish the builds of every host. {@link #losing} has its parameters.
     */
    private static final String MAY_BE_LOST = "(published_on<>? AND held_by=? AND " + HeldBuildRows.LONG_SILENT + " AND "
            + KnownHosts.PUBLISHING_HOST_IS_SILENT + ")\n";

    /**
     * 20 builds and 20 others, so that neither hides the other. Work that a living worker has in hand is not in it, or more
     * than 20 of those would hide what a dead one left. A publication that is this worker's own is in it whatever its lease
     * says, because a failure can leave it so. {@link #unfinished} knows the parameters.
     */
    private static final String UNFINISHED = """
            SELECT * FROM (
            (SELECT * FROM runworker.work_run WHERE state='building' AND updated_at < ? AND
            """ + HeldBuildRows.MAY_BE_ABANDONED + """
             ORDER BY updated_at LIMIT 20) UNION ALL
            (SELECT * FROM runworker.work_run WHERE (state='publishing' AND (
            """ + MAY_BE_TAKEN_OVER + " OR " + MAY_BE_LOST + """
                )) OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.run_claim c
                    WHERE c.run_id=work_run.run_id AND c.slot='cancel'))
                OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                    WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
             ORDER BY (run_id <= ?), run_id LIMIT 20)
            ) page ORDER BY (state='building') DESC, CASE WHEN state='building' THEN updated_at END,
                (run_id <= ?), run_id
            """;

    /** One publication, locked. Parameters: the run, and those of {@link #MAY_BE_TAKEN_OVER}. */
    private static final String SETTLED_ONE =
            "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='publishing' AND " + MAY_BE_TAKEN_OVER + " FOR UPDATE";

    /**
     * A worker from before the names claimed the permit, and started no publisher. Not one that chose the disk: only the host
     * of the build has that. Not one without the time of its permit either: nobody knows whether it started one.
     * A row that names this host already is in it too, so that its publisher counts as a guest. Parameters: the host, the run,
     * and the host.
     */
    private static final String NAMED_BY_A_RECOVERY = """
            UPDATE runworker.work_run SET published_on=? WHERE run_id=? AND state='publishing' AND (published_on=? OR (published_on IS NULL
                AND publisher_started_at IS NULL AND permit_issued_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))
            """;

    private UnfinishedRows() {
    }

    record Page(Instant staleBefore, String cursor) {}

    static PreparedStatement unfinished(Connection c, WorkRunStore asking, Page page) throws SQLException {
        Timestamp stale = Timestamp.from(page.staleBefore());
        Object[] abandoning = {stale, stale, asking.host.id(), stale, stale};
        PreparedStatement ps = c.prepareStatement(UNFINISHED);
        bind(ps, 1, abandoning);
        Object[] taking = settling(asking, stale);
        Object[] lost = losing(asking.host, stale);
        bind(ps, 1 + abandoning.length, taking);
        bind(ps, 1 + abandoning.length + taking.length, lost);
        bind(ps, 1 + abandoning.length + taking.length + lost.length, page.cursor(), page.cursor());
        return ps;
    }

    /**
     * The rule of the list once more, for a claim, without what is lost: that is only ended. It locks the row until the claim
     * is over, so the row gets its host before this look or after the claim, and never between.
     */
    static boolean maySettle(Connection claim, WorkRunStore asking, String runId, Instant staleBefore) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement(SETTLED_ONE)) {
            bind(ps, 1, runId);
            bind(ps, 2, settling(asking, Timestamp.from(staleBefore)));
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /**
     * Part of the claim of a recovery that makes the publisher here, as the claim of a permit does it. Else the row would get
     * the name of the host of the build later, and that one would find no publisher.
     *
     * @return true, also when the row says already where the publisher is, or cannot say it
     */
    static boolean namesThePublisher(Connection claim, RunHost host, String runId) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement(NAMED_BY_A_RECOVERY)) {
            bind(ps, 1, host.id(), runId, host.id());
            if (ps.executeUpdate() == 1) {
                GuestRows.expect(claim, host, runId);
            }
            return true;
        }
    }

    private static Object[] settling(WorkRunStore asking, Timestamp stale) {
        RunHost host = asking.host;
        return new Object[] {host.id(), host.arm(), asking.leases.ownerId(), stale, host.id(), host.id(), stale, stale};
    }

    private static Object[] losing(RunHost host, Timestamp stale) {
        return new Object[] {host.id(), host.armOfDropped(), stale, stale, stale};
    }

    /** @param first the number of the parameter that gets the first value */
    private static void bind(PreparedStatement ps, int first, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            ps.setObject(first + i, values[i]);
        }
    }

    /**
     * Sets the two parameters for this host in {@link #IS_LEFT_TO_THIS_HOST}, which are the first ones of
     * {@link #MAY_BE_CALLED_GONE} too.
     *
     * @return the number of the parameter after them
     */
    static int nameTheHost(PreparedStatement ps, int first, RunHost host) throws SQLException {
        ps.setString(first, host.id());
        ps.setString(first + 1, host.id());
        return first + 2;
    }
}
