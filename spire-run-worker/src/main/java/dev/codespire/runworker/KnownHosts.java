package dev.codespire.runworker;

import dev.codespire.secrets.WithoutText;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The hosts whose run workers have started. A host without a build of its own is known too, so a silent runtime there cannot
 * make another host believe that it is alone (artyomsv/code-spire#680). A name stays after its host was renamed or is gone:
 * then an unnamed row waits for evidence, and nothing is lost.
 */
final class KnownHosts {

    /** No other host of the arm is known, by a start or by a build. Four parameters: the arm and this host, two times. */
    static final String NO_OTHER_ONE = """
            NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.arm=? AND h.host<>?)
            AND NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?)
            """;

    /**
     * No run worker of the host that claimed the last permit gave a sign of life since the time of its one parameter. One that
     * has just started counts at once: it can need minutes until it looks at its publications. For an update of
     * {@code runworker.work_run}.
     */
    static final String PUBLISHING_HOST_IS_SILENT = """
            NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.host=work_run.published_on AND h.seen_at >= ?)
            """;

    /**
     * One that is still being made gets its name in a later sweep, and one that never had a unit left nothing. One whose disk
     * was dropped needs no name where any host closes it ({@link RunHost#armOfDropped}, the second parameter).
     */
    private static final String WITHOUT_A_HOST = """
            SELECT count(*) FROM runworker.work_run WHERE held_on IS NULL AND held_by=? AND released_at IS NULL
                AND state<>'building' AND unit_spec IS NOT NULL
                AND (handoff_dropped_at IS NULL OR held_by IS DISTINCT FROM ?)
            """;

    private static final Logger LOG = Logger.getLogger(KnownHosts.class);

    private KnownHosts() {
    }

    /** A failure stops the start: a host that nobody knows would lose its unnamed builds to another one. */
    static void add(DataSource database, RunHost host) {
        try (Connection c = database.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO runworker.run_host(host,arm,seen_at) VALUES (?,?,now()) ON CONFLICT (host) DO UPDATE SET seen_at=now()")) {
            ps.setString(1, host.id());
            ps.setString(2, host.arm());
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("The host of this run worker could not be recorded", failure);
        }
    }

    /** Only a worker that builds says so: one with its lane off may start before the host that names them. */
    static void warnAboutRowsWithoutAHost(DataSource database, RunHost host) {
        if (!host.takesBuilds()) {
            return;
        }
        try (Connection c = database.getConnection(); PreparedStatement ps = c.prepareStatement(WITHOUT_A_HOST)) {
            ps.setString(1, host.arm());
            ps.setString(2, host.armOfDropped());
            try (ResultSet row = ps.executeQuery()) {
                row.next();
                if (row.getInt(1) > 0) {
                    LOG.warnf("%d finished build(s) of an older run worker name no host, and more than one host is known. No run"
                            + " worker removes them before its runtime lists them or a person gives them a host:"
                            + " deploy/README.md, \"The name of the host\"", row.getInt(1));
                }
            }
        } catch (SQLException failure) {
            LOG.warn("the builds without a host could not be counted", WithoutText.of(failure));
        }
    }
}
