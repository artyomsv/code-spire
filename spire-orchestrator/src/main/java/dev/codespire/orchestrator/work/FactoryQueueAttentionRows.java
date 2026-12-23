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
     * An unconfirmed dispatch has its own row already (RUN_DISPATCH_UNCERTAIN), and one cause is one row. Acknowledged
     * like a refused push: a run left queued by a crash never ends by itself.
     */
    private static final String PAST_THE_LIMIT = "SELECT r.run_id, " + FactorySlots.SLOT_ENDS_AT + " AS since FROM factory_run r"
            + " WHERE " + FactorySlots.OPEN_RUN + " AND r.status <> 'dispatch_uncertain' AND now() >= " + FactorySlots.SLOT_ENDS_AT
            + " AND (r.attention_ack_at IS NULL OR " + FactorySlots.SLOT_ENDS_AT + " > r.attention_ack_at) ORDER BY since DESC, r.run_id LIMIT " + (MAX_ROWS + 1);

    private static final int PAST_THE_LIMIT_BINDS = 3;

    @Inject
    FactorySlots slots;

    public void collect(Connection c, List<AttentionView> rows) throws SQLException {
        noWorker(c, rows);
        runsPastTheLimit(c, rows);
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
                            "/runs", RunAttentionLinks.dismiss(runId)).withSince(StoredTime.of(rs, "since")));
                }
            }
        }
    }
}
