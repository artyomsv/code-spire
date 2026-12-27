package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.FactoryRunProjection.RunPublication;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.UUID;
import javax.sql.DataSource;

/** Where a finished build is kept, as its run worker said (V163). */
final class RunPlaces {

    /** A store was asked for and the run worker said nothing: it is older than the build storage. */
    static final String NOT_SAID = "not_said";

    private static final String CORRECT = """
            WITH before AS (SELECT run_id, held_host FROM factory_run WHERE run_id = ? FOR NO KEY UPDATE)
            UPDATE factory_run r SET held_host = ?, held_host_order = ? FROM before
             WHERE r.run_id = before.run_id AND (r.held_host_order IS NULL OR r.held_host_order < ?)
            RETURNING before.held_host IS DISTINCT FROM r.held_host
            """;

    private RunPlaces() {
    }

    /** Of a plan step that committed nothing: there is no build to keep. */
    private static final String NOWHERE = "NONE";

    /**
     * Once: a redelivered result changes nothing. A name that no host can have is not kept, because no worker could ever read
     * a build that is there.
     */
    static void record(DataSource dataSource, RunResult.RunWorkReady ready) {
        HeldIn place = ready.heldIn();
        if (place == null && !ready.empty()) {
            return;
        }
        boolean isKept = place != null && !ready.empty();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE factory_run SET held_in = ?, held_store_id = CAST(? AS uuid), held_host = ?, held_why = COALESCE(held_why, ?)"
                        + " WHERE run_id = ? AND held_in IS NULL")) {
            ps.setString(1, isKept ? place.kind().name() : NOWHERE);
            ps.setString(2, isKept && place.storeId() != null ? place.storeId().toString() : null);
            ps.setString(3, isKept && HostPlace.isValid(place.host()) ? place.host() : null);
            ps.setString(4, isKept ? place.why() : null);
            ps.setString(5, ready.runId());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record where run " + ready.runId() + " is kept", e);
        }
    }

    /**
     * Keeps the place that a run worker names, unless a later look is known already. One that does not say how late it is never
     * replaces one that did.
     *
     * @return whether the place was another one
     */
    static boolean correct(DataSource dataSource, RunWorkHeldElsewhere said) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(CORRECT)) {
            ps.setString(1, said.heldRunId());
            ps.setString(2, said.place());
            ps.setObject(3, said.placeOrder(), Types.BIGINT);
            ps.setObject(4, said.placeOrder(), Types.BIGINT);
            try (ResultSet kept = ps.executeQuery()) {
                return kept.next() && kept.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to correct where run " + said.heldRunId() + " is kept", e);
        }
    }

    static RunPublication publicationOf(ResultSet run) throws SQLException {
        String item = run.getString("work_item_id");
        if (item == null) {
            return null;
        }
        Timestamp ready = run.getTimestamp("work_ready_at");
        // Read as a nullable column: getInt would turn "no step" into step 1.
        Integer step = run.getObject("step_index", Integer.class);
        String heldIn = ready == null ? null : heldIn(run);
        return new RunPublication(item, run.getString("checkpoint_head"), ready == null ? null : ready.toInstant(),
                run.getObject("active_wall_seconds", Long.class), step,
                step == null ? null : run.getObject("step_total", Integer.class),
                heldIn, HeldIn.Kind.DISK.name().equals(heldIn) ? heldWhy(run) : null,
                HeldIn.Kind.DISK.name().equals(heldIn) ? run.getString("held_host") : null);
    }

    /** A finished build whose run worker said nothing is on its disk. */
    private static String heldIn(ResultSet run) throws SQLException {
        String said = run.getString("held_in");
        if (said == null) {
            return HeldIn.Kind.DISK.name();
        }
        return NOWHERE.equals(said) ? null : said;
    }

    private static String heldWhy(ResultSet run) throws SQLException {
        String why = run.getString("held_why");
        boolean isUnsaid = run.getString("held_in") == null && run.getObject("asked_store_id", UUID.class) != null;
        return why == null && isUnsaid ? NOT_SAID : why;
    }
}
