package dev.codespire.orchestrator.buildstore;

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
     * failed has ended: a Retry of it starts again from the base.
     */
    private static final String NEEDS_IT = """
            (r.held_store_id = s.id OR (r.asked_store_id = s.id AND r.held_in IS NULL AND r.held_why IS NULL
                AND r.work_ready_at IS NULL AND r.ended_at IS NULL))
            AND w.workflow_status NOT IN ('completed', 'retired', 'stopped', 'failed', 'not_eligible')
            """;

    private static final String WAITING = "(SELECT count(*) FROM factory_run r JOIN work_item w ON w.id = r.work_item_id"
            + " WHERE " + NEEDS_IT + ")";

    @Inject
    DataSource dataSource;

    /**
     * @param waiting      builds of items that have not ended; the store cannot be deleted while there is one
     * @param newestKeptAt when the last build that was ever kept there finished, or null
     */
    record Use(int waiting, Instant newestKeptAt) {

        static final Use NONE = new Use(0, null);
    }

    Map<UUID, Use> all() {
        String sql = "SELECT s.id, " + WAITING + " AS waiting, (SELECT max(k.work_ready_at) FROM factory_run k"
                + " WHERE k.held_store_id = s.id) AS newest FROM build_store s WHERE s.deleted_at IS NULL";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            Map<UUID, Use> uses = new HashMap<>();
            while (rs.next()) {
                Timestamp newest = rs.getTimestamp("newest");
                uses.put(rs.getObject("id", UUID.class),
                        new Use(rs.getInt("waiting"), newest == null ? null : newest.toInstant()));
            }
            return uses;
        } catch (SQLException e) {
            throw new IllegalStateException("failed to read which builds use a build store", e);
        }
    }
}
