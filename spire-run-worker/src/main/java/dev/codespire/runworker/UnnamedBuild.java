package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * A build whose unit is on this host and is about to be removed. When an older worker wrote its row, the row names no host, and
 * after the removal nothing here shows any more whose build it was.
 */
record UnnamedBuild(RunHandle unit, PublicationRuntime runtime) {

    /** For a build in a store the unit may be a publisher only ({@link HeldHosts#isMadeHere}): then the row stays as it is. */
    void name(DataSource database, RunHost host) {
        try {
            if (needsThisHost(database)) {
                write(database, host);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The host of a build could not be written before its removal", failure);
        }
    }

    private boolean needsThisHost(DataSource database) throws SQLException {
        boolean isStored;
        try (Connection c = database.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT stored_at IS NOT NULL FROM runworker.work_run WHERE run_id=? AND held_on IS NULL")) {
            ps.setString(1, unit.runId());
            try (ResultSet row = ps.executeQuery()) {
                if (!row.next()) {
                    return false;
                }
                isStored = row.getBoolean(1);
            }
        }
        return HeldHosts.isMadeHere(runtime, unit, isStored); // No connection is held while the runtime is asked.
    }

    private void write(DataSource database, RunHost host) throws SQLException {
        try (Connection c = database.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET held_on=? WHERE run_id=? AND held_on IS NULL")) {
            ps.setString(1, host.id());
            ps.setString(2, unit.runId());
            ps.executeUpdate();
        }
    }
}
