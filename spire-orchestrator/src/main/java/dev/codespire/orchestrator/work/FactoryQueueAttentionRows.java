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
 * The factory queue's rows for the bell: work waits and no run worker can take it, and a run without news whose slot
 * was given back. No text holds a count or a time: the bell pushes the whole list on every change of a row.
 */
@ApplicationScoped
public class FactoryQueueAttentionRows {

    static final String NO_WORKER_CODE = "FACTORY_NO_RUN_WORKER";

    static final String LIMIT_CODE = "RUN_SLOT_LIMIT_PASSED";

    private static final int MAX_ROWS = 5;

    /**
     * One bind: the hold limit. An unconfirmed dispatch has its own row already (RUN_DISPATCH_UNCERTAIN), and one cause
     * is one row. A run that a worker at work lists still counts, however long it takes ({@link SlotCount}).
     */
    private static final String IS_OVERDUE = FactorySlots.OPEN_RUN + " AND r.status <> 'dispatch_uncertain' AND now() >= "
            + FactorySlots.SLOT_ENDS_AT
            + " AND NOT EXISTS (SELECT 1 FROM run_worker_hold h JOIN run_worker w ON w.worker_id = h.worker_id"
            + " WHERE h.hold_id = r.run_id AND h.is_held AND NOT w.is_stopped"
            + " AND w.seen_at > now() - make_interval(secs => " + FactorySlots.WORKER_SILENCE.toSeconds() + "))";

    /** A person can dismiss a row, because a run left queued by a crash never ends by itself. */
    private static final String PAST_THE_LIMIT = "SELECT r.run_id, " + FactorySlots.SLOT_ENDS_AT + " AS since FROM factory_run r"
            + " WHERE " + IS_OVERDUE
            + " AND (r.slot_ack_at IS NULL OR " + FactorySlots.SLOT_ENDS_AT + " > r.slot_ack_at) ORDER BY since DESC, r.run_id LIMIT " + (MAX_ROWS + 1);

    private static final int PAST_THE_LIMIT_BINDS = 3;

    private static final String DISMISS = "UPDATE factory_run r SET slot_ack_at = now() WHERE r.run_id = ? AND " + IS_OVERDUE;

    @Inject
    DataSource dataSource;

    @Inject
    FactorySlots slots;

    public void collect(Connection c, List<AttentionView> rows) throws SQLException {
        noWorker(c, rows);
        runsPastTheLimit(c, rows);
    }

    /** Dismisses the row of a run past the limit. A run that ended or got a new limit since then is left alone. */
    void dismiss(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(DISMISS)) {
            ps.setString(1, runId);
            ps.setLong(2, slots.holdLimit().toSeconds());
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

    private void runsPastTheLimit(Connection c, List<AttentionView> rows) throws SQLException {
        int listed = 0;
        try (PreparedStatement ps = c.prepareStatement(PAST_THE_LIMIT)) {
            for (int bind = 1; bind <= PAST_THE_LIMIT_BINDS; bind++) {
                ps.setLong(bind, slots.holdLimit().toSeconds());
            }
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
