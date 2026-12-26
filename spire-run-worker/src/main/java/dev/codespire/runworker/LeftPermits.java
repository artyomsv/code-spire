package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationKey;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The builds that wait after a give-back while their row still names the permit, as {@link DeclinedPermits} asks for them. */
final class LeftPermits {

    /** A permit that was given back: its build waits, and the arm may still have its publisher. */
    record GivenBack(PublicationKey binding, UUID permit) {
    }

    /**
     * The publisher of a permit is on the host that claimed it. When an older worker claimed it, the row names none: then the host
     * of the build decides, and without that one the arm. Three parameters: the arm, and this host two times.
     */
    private static final String IS_LEFT_HERE =
            "state='ready' AND permit_id IS NOT NULL AND held_by=? AND COALESCE(given_back_on,held_on,?)=?";

    /**
     * The last permit was given back, and {@link #IS_LEFT_HERE} says that it was another host's, or this one's under an older
     * name. Four parameters: the run, the arm, and this host two times.
     */
    private static final String WAS_LAST_ELSEWHERE = """
            SELECT binding FROM runworker.work_run WHERE run_id=? AND state='ready' AND permit_issued_at IS NOT NULL
                AND held_by=? AND COALESCE(given_back_on,held_on,?)<>?
            """;

    private LeftPermits() {
    }

    /** The publisher that this delivery may have here from an earlier permit, which another host's permit has hidden. */
    static Optional<GivenBack> earlier(Connection c, RunHost host, RunCommand.PublishWorkRun request) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WAS_LAST_ELSEWHERE)) {
            ps.setString(1, request.runId());
            ps.setString(2, host.arm());
            ps.setString(3, host.id());
            ps.setString(4, host.id());
            try (ResultSet row = ps.executeQuery()) {
                return row.next()
                        ? Optional.of(new GivenBack(new PublicationKey(row.getString(1)), request.permit().deliveryAttemptId()))
                        : Optional.empty();
            }
        }
    }

    /** In a new order each time. */
    static List<DeclinedPermits.Left> here(Connection c, RunHost host, int limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT run_id,permit_id FROM runworker.work_run WHERE " + IS_LEFT_HERE + " ORDER BY random() LIMIT ?")) {
            bind(ps, host);
            ps.setInt(4, limit);
            List<DeclinedPermits.Left> left = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    left.add(new DeclinedPermits.Left(rows.getString(1), rows.getObject(2, UUID.class)));
                }
            }
            return List.copyOf(left);
        }
    }

    static Optional<GivenBack> of(Connection c, RunHost host, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT binding,permit_id FROM runworker.work_run WHERE " + IS_LEFT_HERE + " AND run_id=?")) {
            bind(ps, host);
            ps.setString(4, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next()
                        ? Optional.of(new GivenBack(new PublicationKey(row.getString(1)), row.getObject(2, UUID.class)))
                        : Optional.empty();
            }
        }
    }

    /**
     * Once this host has nothing more of that permit. The caller holds {@link HeldBuildRows#lockForRemoval}. A row that got
     * another host since the look keeps the permit: that host may have its publisher.
     */
    static void forget(Connection c, RunHost host, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET permit_id=NULL WHERE " + IS_LEFT_HERE + " AND run_id=?")) {
            bind(ps, host);
            ps.setString(4, runId);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, RunHost host) throws SQLException {
        ps.setString(1, host.arm());
        ps.setString(2, host.id());
        ps.setString(3, host.id());
    }
}
