package dev.codespire.orchestrator.work;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.attention.RunAttentionLinks;
import dev.codespire.orchestrator.attention.StoredTime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/**
 * The factory queue's rows for the bell: work waits and no run worker can take it, work waits for the host that has its build,
 * and a run without news whose slot was given back. No text holds a count or a time: the bell pushes the whole list on every change of a row.
 */
@ApplicationScoped
public class FactoryQueueAttentionRows {

    static final String NO_WORKER_CODE = "FACTORY_NO_RUN_WORKER";

    static final String LIMIT_CODE = "RUN_SLOT_LIMIT_PASSED";

    static final String HOST_AWAY_CODE = "FACTORY_HOST_AWAY";

    private static final int MAX_ROWS = 5;

    /** One bind: the reason of a delivery that waits for a host. */
    private static final String WAITS_FOR_A_HOST = "SELECT EXISTS (SELECT 1 FROM work_run_effect WHERE state = 'pending'"
            + " AND waits_for_host_since IS NOT NULL) OR EXISTS (SELECT 1 FROM work_verify_effect WHERE state = 'pending'"
            + " AND waits_for_host_since IS NOT NULL) OR EXISTS (SELECT 1 FROM work_delivery_effect WHERE state = 'pending' AND reason = ?)";

    /**
     * One bind: the runs whose slot was given back ({@link FactorySlots#pastTheLimit}). Which ones these are is decided there and
     * nowhere else. An unconfirmed dispatch has its own row already (RUN_DISPATCH_UNCERTAIN), and one cause is one row.
     */
    private static final String IS_OVERDUE = FactorySlots.OPEN_RUN + " AND r.status <> 'dispatch_uncertain' AND r.run_id = ANY(?)";

    /** A person can dismiss a row, because a run left queued by a crash never ends by itself. */
    private static final String PAST_THE_LIMIT = "SELECT r.run_id, " + FactorySlots.SLOT_ENDS_AT + " AS since FROM factory_run r"
            + " WHERE " + IS_OVERDUE
            + " AND (r.slot_ack_at IS NULL OR " + FactorySlots.SLOT_ENDS_AT + " > r.slot_ack_at) ORDER BY since DESC, r.run_id LIMIT " + (MAX_ROWS + 1);

    private static final String DISMISS = "UPDATE factory_run r SET slot_ack_at = now() WHERE r.run_id = ? AND " + IS_OVERDUE;

    @Inject
    DataSource dataSource;

    @Inject
    FactorySlots slots;

    public void collect(Connection c, List<AttentionView> rows) throws SQLException {
        noWorker(c, rows);
        hostAway(c, rows);
        runsPastTheLimit(c, rows);
    }

    /** Dismisses the row of a run past the limit. A run that ended or got a new limit since then is left alone. */
    void dismiss(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(DISMISS)) {
            ps.setString(1, runId);
            ps.setArray(2, c.createArrayOf("text", slots.pastTheLimit(c).toArray()));
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    /** Only while work waits: a deployment whose workers do reviews only has nothing to repair. */
    private void noWorker(Connection c, List<AttentionView> rows) throws SQLException {
        if (slots.usage(c).hasNoWorker() && !FactoryQueueRows.pending(c).isEmpty()) {
            rows.add(new AttentionView(NO_WORKER_CODE, Severity.BLOCKING, null,
                    "Factory work is waiting and no run worker takes it. Start a run worker whose build lane is on"
                            + " (SPIRE_RUN_BUILD_LANE). The work then starts by itself.", "/work-items"));
        }
    }

    /** One row for all of them. The item says which work waits. */
    private static void hostAway(Connection c, List<AttentionView> rows) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(WAITS_FOR_A_HOST)) {
            ps.setString(1, WorkDeliveryHosts.REASON);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getBoolean(1)) {
                    rows.add(new AttentionView(HOST_AWAY_CODE, Severity.WARNING, null,
                            "Factory work waits for the host that has its finished build, and no run worker there takes it."
                                    + " Start the run worker of that host. A delivery waits until then. Other work ends or starts"
                                    + " from the base after the limit (" + WorkHostWait.VARIABLE + ").", "/work-items"));
                }
            }
        }
    }

    private void runsPastTheLimit(Connection c, List<AttentionView> rows) throws SQLException {
        int listed = 0;
        try (PreparedStatement ps = c.prepareStatement(PAST_THE_LIMIT)) {
            ps.setLong(1, slots.holdLimit().toSeconds());
            ps.setArray(2, c.createArrayOf("text", slots.pastTheLimit(c).toArray()));
            ps.setLong(3, slots.holdLimit().toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (listed == MAX_ROWS) {
                        rows.add(new AttentionView(LIMIT_CODE, Severity.WARNING, null,
                                "Further run(s) still open after the slot limit, not listed individually.", "/runs"));
                        return;
                    }
                    listed++;
                    String runId = rs.getString("run_id");
                    rows.add(new AttentionView(LIMIT_CODE, Severity.WARNING, runId,
                            "Run " + runId + " is still open after the slot limit (" + FactorySlots.VARIABLE + "). It no longer"
                                    + " counts against the build slots. Cancel the run if it does not work any more.",
                            "/runs", RunAttentionLinks.dismissSlotLimit(runId)).withSince(StoredTime.of(rs, "since")));
                }
            }
        }
    }
}
