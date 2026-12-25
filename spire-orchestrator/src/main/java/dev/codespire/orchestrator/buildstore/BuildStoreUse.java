package dev.codespire.orchestrator.buildstore;

import dev.codespire.contract.store.HeldIn;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

/** Which builds need a build store. */
@ApplicationScoped
class BuildStoreUse {

    /**
     * A finished build that is in the store, or a build that was sent with it and has not said yet where it is. A run that
     * has a reason from its start was sent without the store, whose keys could not be read. An item that was stopped or
     * failed has ended: a Retry of it starts again from the base. One that stopped at a limit goes on from its builds when
     * an admin raises its limits, so it needs them until they are held (artyomsv/code-spire#755). A plan could start from a
     * checkpoint for longer, until the run worker removes it, but nothing here learns of that: after the hold the store may
     * be deleted, and the raise is then refused (WorkLimitStopBuilds).
     */
    private static final String NEEDS_IT = """
            (r.held_store_id = s.id OR (r.asked_store_id = s.id AND r.held_in IS NULL AND r.held_why IS NULL
                AND r.work_ready_at IS NULL AND r.ended_at IS NULL))
            AND (w.workflow_status NOT IN ('completed', 'retired', 'stopped', 'failed', 'not_eligible')
                OR (w.workflow_status = 'stopped' AND w.reason = 'policy_cap_reached'
                    AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id = r.run_id)))
            """;

    private static final String WAITING = "(SELECT count(*) FROM factory_run r JOIN work_item w ON w.id = r.work_item_id"
            + " WHERE " + NEEDS_IT + ")";

    /**
     * A run that was sent with the store may have left an object there that nobody recorded: the store did not confirm it, or
     * the run failed or was stopped after its upload. Left out is only a run that certainly uploaded nothing: one that got no
     * keys, one whose run worker cannot upload, and a plan step that committed nothing.
     */
    private static final String MAY_HAVE_SENT = "(k.asked_store_id = s.id OR k.held_store_id = s.id)"
            + " AND k.held_in IS DISTINCT FROM 'NONE' AND (k.held_why IS NULL OR k.held_why NOT IN ('"
            + SealedBuildStores.Selected.KEYS_UNREADABLE + "', '" + HeldIn.NOT_SUPPORTED + "'))";

    private static final String USES = "SELECT s.id, " + WAITING + " AS waiting, (SELECT max(k.work_ready_at) FROM factory_run k"
            + " WHERE k.held_store_id = s.id) AS newest, (SELECT max(GREATEST(k.work_ready_at, k.ended_at)) FROM factory_run k"
            + " WHERE " + MAY_HAVE_SENT + ") AS newest_sent FROM build_store s WHERE s.deleted_at IS NULL";

    @Inject
    DataSource dataSource;

    /**
     * @param waiting      builds of items that have not ended or may go on; the store cannot be deleted while there is one
     * @param newestKeptAt when the last build that was ever kept there finished, or null
     * @param newestSentAt when the last run that may have left an object there finished or ended, or null when none did
     */
    record Use(int waiting, Instant newestKeptAt, Instant newestSentAt) {

        static final Use NONE = new Use(0, null, null);
    }

    Map<UUID, Use> all() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(USES);
             ResultSet rs = ps.executeQuery()) {
            Map<UUID, Use> uses = new HashMap<>();
            while (rs.next()) {
                uses.put(rs.getObject("id", UUID.class),
                        new Use(rs.getInt("waiting"), instant(rs, "newest"), instant(rs, "newest_sent")));
            }
            return uses;
        } catch (SQLException e) {
            throw new IllegalStateException("failed to read which builds use a build store", e);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }
}
