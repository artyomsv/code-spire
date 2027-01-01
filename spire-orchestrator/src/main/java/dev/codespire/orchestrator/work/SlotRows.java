package dev.codespire.orchestrator.work;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads what {@link SlotCount} counts. */
final class SlotRows {

    /**
     * The workers and their lists in one statement. A claim reads at READ COMMITTED: in two statements an id could leave the
     * list of its worker in between, and be in neither.
     */
    private static final String WORKERS = "SELECT w.worker_id, w.build_slots, w.seen_at, w.is_stopped, w.partitions, w.host, w.tool_images IS NOT NULL AS makes_images,"
            + " h.hold_id, h.is_held, h.seen_at AS listed_at FROM run_worker w"
            + " LEFT JOIN run_worker_hold h ON h.worker_id = w.worker_id ORDER BY w.worker_id, h.hold_id";

    /**
     * One bind: the handover limit in seconds. The item completes the attempt of the build in the transaction that makes
     * what comes next: the check, the next step, the delivery or a gate. From then on that row counts, not the build, also
     * when {@code ready_processed} is not written yet. The late result of a stopped item completes no attempt, and only
     * {@code ready_processed} ends that one. A run that no work item asked for has no effect row and never waits here.
     */
    private static final String HANDED_OVER = "SELECT r.run_id, r.repository_id, r.dispatched_partition, false, true, r.held_host"
            + " FROM factory_run r JOIN work_run_effect b ON b.run_id = r.run_id"
            + " JOIN work_phase_attempt a ON a.id = b.attempt_id"
            + " WHERE r.status = 'awaiting_delivery' AND NOT b.ready_processed AND a.state = 'started'"
            + " AND now() < r.work_ready_at + make_interval(secs => ?)";

    /** The checks that a worker may still have. */
    static final String OPEN_CHECK = "e.state IN ('sent','uncertain')";

    private static final String OPEN = "SELECT r.run_id AS id, r.repository_id, r.dispatched_partition,"
            + " COALESCE(now() >= " + FactorySlots.SLOT_ENDS_AT + ", true) AS is_past_limit, false AS is_handover, NULL::text AS place"
            + " FROM factory_run r WHERE " + FactorySlots.OPEN_RUN
            + " UNION ALL " + HANDED_OVER
            + " UNION ALL SELECT e.attempt_id::text, w.repository_id, e.dispatched_partition, false, false, NULL::text"
            + " FROM work_verify_effect e JOIN work_item w ON w.id = e.work_item_id WHERE " + OPEN_CHECK;

    private SlotRows() {
    }

    static SlotCount.Workers workers(Connection c) throws SQLException {
        Map<String, SlotCount.Worker> workers = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(WORKERS); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                SlotCount.Worker worker = workers.get(rs.getString("worker_id"));
                if (worker == null) {
                    worker = worker(rs);
                    workers.put(worker.id(), worker);
                }
                if (rs.getString("hold_id") != null) {
                    worker.listings().add(new SlotCount.Listing(rs.getString("hold_id"), rs.getBoolean("is_held"),
                            rs.getTimestamp("listed_at").toInstant()));
                }
            }
        }
        return new SlotCount.Workers(List.copyOf(workers.values()));
    }

    private static SlotCount.Worker worker(ResultSet rs) throws SQLException {
        Array partitions = rs.getArray("partitions");
        return new SlotCount.Worker(rs.getString("worker_id"), rs.getInt("build_slots"), rs.getTimestamp("seen_at").toInstant(),
                rs.getBoolean("is_stopped"), partitions == null ? null : List.of((Integer[]) partitions.getArray()), new ArrayList<>(),
                rs.getString("host"), rs.getBoolean("makes_images"));
    }

    /** A run past the limit is one of them: a worker may still list it. */
    static List<SlotCount.Holder> open(Connection c, Duration holdLimit) throws SQLException {
        List<SlotCount.Holder> open = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(OPEN)) {
            ps.setLong(1, holdLimit.toSeconds());
            ps.setLong(2, FactorySlots.HANDOVER_LIMIT.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    open.add(new SlotCount.Holder(rs.getString("id"), rs.getObject("repository_id", UUID.class),
                            rs.getObject("dispatched_partition", Integer.class), rs.getBoolean("is_past_limit"),
                            rs.getBoolean("is_handover"), rs.getString("place")));
                }
            }
        }
        return open;
    }

    static Instant now(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT now()"); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getTimestamp(1).toInstant();
        }
    }
}
