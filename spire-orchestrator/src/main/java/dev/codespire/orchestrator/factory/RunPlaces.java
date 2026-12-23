package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

/** Where a finished build is kept, as its run worker said (V163). */
final class RunPlaces {

    /** A store was asked for and the run worker said nothing: it is older than the build storage. */
    static final String NOT_SAID = "not_said";

    private RunPlaces() {
    }

    /** Once: a redelivered result changes nothing. */
    static void record(DataSource dataSource, RunResult.RunWorkReady ready) {
        HeldIn place = ready.heldIn();
        if (place == null) {
            return;
        }
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE factory_run SET held_in = ?, held_store_id = CAST(? AS uuid), held_host = ?, held_why = ?"
                        + " WHERE run_id = ? AND held_in IS NULL")) {
            ps.setString(1, place.kind().name());
            ps.setString(2, place.storeId() == null ? null : place.storeId().toString());
            ps.setString(3, place.host());
            ps.setString(4, place.why());
            ps.setString(5, ready.runId());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record where run " + ready.runId() + " is kept", e);
        }
    }

    /** A finished build whose run worker said nothing is on its disk. */
    static String heldIn(ResultSet run) throws SQLException {
        String said = run.getString("held_in");
        return said == null && run.getTimestamp("work_ready_at") != null ? HeldIn.Kind.DISK.name() : said;
    }

    static String heldWhy(ResultSet run) throws SQLException {
        boolean isUnsaid = run.getString("held_in") == null && run.getTimestamp("work_ready_at") != null
                && run.getObject("asked_store_id", UUID.class) != null;
        return isUnsaid ? NOT_SAID : run.getString("held_why");
    }
}
