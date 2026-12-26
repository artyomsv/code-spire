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
     * The asking worker's daemon may have the publisher of this build. One that reads the disk is on the host of the build, and
     * another host would find nothing there and call it gone. Where one that reads a store is, or one of a build without a
     * host, the row does not say. Its parameters are those of {@link #nameTheHost}.
     */
    static final String PUBLISHER_MAY_BE_HERE = "(" + HeldHosts.IS_HERE
            + " OR held_on IS NULL OR (stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))";

    /**
     * No worker has this publication in hand, and the asking one may look for its publisher. One on the disk of another host
     * waits until it is {@link HeldBuildRows#LONG_SILENT}. Parameters: the time before which a worker is silent, those of
     * {@link #nameTheHost}, and that time twice.
     */
    static final String IS_LEFT_TO_THIS_HOST =
            HeldBuildRows.NO_LIVE_OWNER + " AND (" + PUBLISHER_MAY_BE_HERE + " OR " + HeldBuildRows.LONG_SILENT + ")";

    /**
     * The asking worker looked for the publisher and may say that it is gone. Its own lease is fresh by then, so the silence is
     * that of the row alone: neither the claim of a recovery nor a name changes {@code updated_at}. Parameters: those of
     * {@link #nameTheHost}, and the time before which a worker is silent.
     */
    static final String MAY_BE_CALLED_GONE = "(" + PUBLISHER_MAY_BE_HERE + " OR updated_at < " + HeldBuildRows.LONG_AGO + ")";

    /**
     * A publication that a worker may settle: its own, or one that {@link #IS_LEFT_TO_THIS_HOST}. {@link #settling} has its
     * parameters.
     */
    private static final String MAY_BE_SETTLED = """
            held_by=? AND (EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?)
                OR (
            """ + IS_LEFT_TO_THIS_HOST + "))\n";

    /**
     * 20 builds and 20 others, so that neither hides the other. Work that a living worker has in hand is not in it, or more
     * than 20 of those would hide what a dead one left. A publication that is this worker's own is in it whatever its lease
     * says, because a failure can leave it so. {@link #unfinished} knows the parameters.
     */
    private static final String UNFINISHED = """
            (SELECT * FROM runworker.work_run WHERE state='building' AND updated_at < ? AND
            """ + HeldBuildRows.MAY_BE_ABANDONED + """
             ORDER BY updated_at LIMIT 20) UNION ALL
            (SELECT * FROM runworker.work_run WHERE (state='publishing' AND
            """ + MAY_BE_SETTLED + """
                ) OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.run_claim c
                    WHERE c.run_id=work_run.run_id AND c.slot='cancel'))
                OR (state='ready' AND EXISTS (SELECT 1 FROM runworker.work_publication_revocation h
                    WHERE h.run_id=work_run.run_id AND h.binding=work_run.binding))
             ORDER BY updated_at LIMIT 20)
            """;

    /** One publication, locked. Parameters: the run, and those of {@link #MAY_BE_SETTLED}. */
    private static final String SETTLED_ONE =
            "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='publishing' AND " + MAY_BE_SETTLED + " FOR UPDATE";

    private UnfinishedRows() {
    }

    /** @param staleBefore a sign of life from before it is of a worker that is gone */
    static PreparedStatement unfinished(Connection c, WorkRunStore asking, Instant staleBefore) throws SQLException {
        Timestamp stale = Timestamp.from(staleBefore);
        Object[] abandoning = {stale, stale, asking.host.id(), stale, stale};
        PreparedStatement ps = c.prepareStatement(UNFINISHED);
        bind(ps, 1, abandoning);
        bind(ps, 1 + abandoning.length, settling(asking, stale));
        return ps;
    }

    /**
     * The rule of the list once more, for a claim. It locks the row until the claim is over, so the row gets its host before
     * this look or after the claim, and never between.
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

    private static Object[] settling(WorkRunStore asking, Timestamp stale) {
        RunHost host = asking.host;
        return new Object[] {host.arm(), asking.leases.ownerId(), stale, host.id(), stale, stale};
    }

    /** @param first the number of the parameter that gets the first value */
    private static void bind(PreparedStatement ps, int first, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            ps.setObject(first + i, values[i]);
        }
    }

    /**
     * Sets the parameters of {@link #PUBLISHER_MAY_BE_HERE}.
     *
     * @return the number of the parameter after them
     */
    static int nameTheHost(PreparedStatement ps, int first, RunHost host) throws SQLException {
        ps.setString(first, host.id());
        return first + 1;
    }

    /**
     * After a give-back, once this host has nothing more of that permit. The caller holds {@link HeldBuildRows#lock}. A row that
     * got another host since the look keeps the permit: that host may have its publisher.
     */
    static void forgetPermit(Connection c, RunHost host, String heldRunId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET permit_id=NULL WHERE run_id=? AND state='ready' AND " + PUBLISHER_MAY_BE_HERE)) {
            ps.setString(1, heldRunId);
            nameTheHost(ps, 2, host);
            ps.executeUpdate();
        }
    }
}
