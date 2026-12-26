package dev.codespire.runworker;

import dev.codespire.runtime.PublicationKey;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Which hosts may have containers of a stored build beside the build itself: a check, or the publisher of a permit
 * (artyomsv/code-spire#680). Only on an arm that reads such a build from its store on any host. The host that made the build
 * is one of them too: once its disk was dropped, another host may record the build as removed.
 */
@ApplicationScoped
public class GuestRows {

    private static final int BATCH = 20;

    /** Its disk was not dropped and the build was not released. */
    private static final String IS_ON_A_DISK = "(r.handoff_dropped_at IS NULL AND r.released_at IS NULL)";

    /**
     * Nothing of this host uses the build now. On the host that has the disk of the build, the disk must be gone too: a
     * removal takes everything of the build. A row that names no host counts as one of this host, so it only waits longer.
     * Another name can be an older one of this host. So any open publication counts, and any check that a living worker runs.
     * Two parameters: this host, and the seconds after which the owner of a check is silent.
     */
    private static final String REMOVABLE = """
            g.host=? AND r.run_id=g.run_id AND r.state<>'publishing'
            AND NOT (COALESCE(r.held_on,g.host)=g.host AND %s)
            AND NOT EXISTS (SELECT 1 FROM runworker.work_verify v
                WHERE v.run_id=g.run_id AND v.state='running' AND (COALESCE(v.ran_on,g.host)=g.host OR NOT (%s)))
            """.formatted(IS_ON_A_DISK, HeldBuildRows.OWNER_IS_SILENT);

    /**
     * @param binding   what a removal must name, or the arm refuses it
     * @param isOnADisk whether some host still has the build on its disk. By its row it is another one, but that can be an
     *                  older name of this one. Once false it stays false
     */
    record Guest(String runId, PublicationKey binding, boolean isOnADisk) {
    }

    @ConfigProperty(name = "spire.run.orphan-stale-after-seconds")
    long staleAfterSeconds;

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    /** Part of a claim's own transaction, so a worker that dies right after it leaves the row to the next one. */
    static void expect(Connection claim, RunHost host, String runId) throws SQLException {
        try (PreparedStatement ps = claim.prepareStatement("""
                INSERT INTO runworker.work_guest(host,run_id)
                SELECT ?,run_id FROM runworker.work_run WHERE run_id=? AND stored_at IS NOT NULL AND held_by=?
                ON CONFLICT DO NOTHING
                """)) {
            ps.setString(1, host.id());
            ps.setString(2, runId);
            ps.setString(3, host.armOfDropped());
            ps.executeUpdate();
        }
    }

    /** In a new order each time, so that one whose removal fails holds up no other one. */
    List<Guest> removable() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT g.run_id,r.binding," + IS_ON_A_DISK + " FROM runworker.work_guest g, runworker.work_run r WHERE "
                        + REMOVABLE + " ORDER BY random() LIMIT ?")) {
            ps.setString(1, host.id());
            ps.setDouble(2, staleAfterSeconds);
            ps.setInt(3, BATCH);
            List<Guest> guests = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    guests.add(new Guest(rows.getString(1), new PublicationKey(rows.getString(2)), rows.getBoolean(3)));
                }
            }
            return List.copyOf(guests);
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    /**
     * Forgets the guest once the removal returned. All of it under {@link HeldBuildRows#lockForRemoval}, which a check and a
     * permit on this host take before they write their row, so neither can begin here meanwhile. Another host goes on: the
     * runtime of this one may never answer.
     *
     * @param removal says whether it removed something. The row stays when it says no, or throws
     * @return false when somebody uses the build or its lock, when nothing was removed, or when the row is gone
     */
    boolean remove(Guest guest, Predicate<Guest> removal) {
        try {
            return BuildTransaction.under(dataSource, c -> HeldBuildRows.lockForRemoval(c, host, guest.runId()),
                    c -> isRemovable(c, guest) && removal.test(guest) && isForgotten(c, guest));
        } catch (SQLException failure) {
            throw failed(failure);
        }
    }

    private boolean isRemovable(Connection c, Guest guest) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_guest g, runworker.work_run r WHERE " + REMOVABLE + " AND g.run_id=?")) {
            ps.setString(1, host.id());
            ps.setDouble(2, staleAfterSeconds);
            ps.setString(3, guest.runId());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    private boolean isForgotten(Connection c, Guest guest) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM runworker.work_guest WHERE host=? AND run_id=?")) {
            ps.setString(1, host.id());
            ps.setString(2, guest.runId());
            return ps.executeUpdate() == 1;
        }
    }

    private static IllegalStateException failed(SQLException failure) {
        return new IllegalStateException("What this host has of a stored build could not be read or recorded", failure);
    }
}
