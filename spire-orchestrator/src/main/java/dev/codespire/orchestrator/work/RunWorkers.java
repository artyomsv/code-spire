package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.event.ToolImages;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;

/** The last status of each run worker, and what each one said that it holds. {@link SlotRows} reads them. */
@ApplicationScoped
public class RunWorkers {

    /** A worker's id is new at each start, so the old ones are removed. */
    static final Duration FORGET_AFTER = Duration.ofHours(24);

    /** Whether the command that a list named is still open. */
    private static final String IS_OPEN = "(EXISTS (SELECT 1 FROM factory_run r WHERE r.run_id = h.hold_id AND " + FactorySlots.OPEN_RUN
            + ") OR EXISTS (SELECT 1 FROM work_verify_effect e WHERE e.attempt_id::text = h.hold_id AND " + SlotRows.OPEN_CHECK + "))";

    @Inject
    DataSource dataSource;

    /** One run worker whose slots count now. */
    public record Seen(String arm, int slots, Instant seenAt) {
    }

    /**
     * Keeps the status, and forgets the workers not seen for a day. Only a status that was just kept removes others, so
     * the table never becomes empty again: an empty one means that no worker ever reported.
     *
     * <p>A status that is not newer than the stored one is dropped whole: a record read twice says nothing about the
     * worker now, and an old one must not put back the slots of a worker that said 0. The worker counts its own statuses,
     * so this holds for a topic that was made again too, and no two clocks are compared.
     *
     * <p>The worker and its list are written together, so nobody reads the one of a new status with the other of an old one.
     */
    void keep(RunWorkerStatus status) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (isNewer(c, status)) {
                    if (status.holds() != null) {
                        keepHolds(c, status);
                    }
                    forget(c);
                }
            } catch (SQLException failure) {
                throw WorkSourceRegistry.database(failure);
            }
        });
    }

    private static boolean isNewer(Connection c, RunWorkerStatus status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO run_worker (worker_id, arm, build_slots, sequence, seen_at, partitions, is_stopped, host,
                                        tool_images)
                VALUES (?, ?, ?, ?, now(), ?, ?, ?, ?)
                ON CONFLICT (worker_id) DO UPDATE
                   SET arm = EXCLUDED.arm, build_slots = EXCLUDED.build_slots, sequence = EXCLUDED.sequence,
                       seen_at = EXCLUDED.seen_at, partitions = EXCLUDED.partitions, is_stopped = EXCLUDED.is_stopped,
                       host = EXCLUDED.host, tool_images = EXCLUDED.tool_images
                 WHERE run_worker.sequence < EXCLUDED.sequence
                """)) {
            ps.setString(1, status.workerId());
            ps.setString(2, status.arm());
            ps.setInt(3, status.buildSlots());
            ps.setLong(4, status.sequence());
            ps.setArray(5, status.partitions() == null ? null : c.createArrayOf("integer", status.partitions().toArray()));
            ps.setBoolean(6, Boolean.TRUE.equals(status.stopped()));
            ps.setString(7, status.host());
            ps.setString(8, status.toolImages() == null ? null : status.toolImages().name());
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * An id that is not in the list any more keeps its row: {@link SlotCount} must know that a worker had it. First every id
     * leaves the list, and then those of this status come back. That is one transaction, so nobody reads the time between.
     */
    private static void keepHolds(Connection c, RunWorkerStatus status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE run_worker_hold SET is_held = false, seen_at = now()"
                + " WHERE worker_id = ? AND is_held")) {
            ps.setString(1, status.workerId());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO run_worker_hold (worker_id, hold_id, is_held, seen_at)"
                + " SELECT DISTINCT ?, id, true, now() FROM unnest(?) AS id"
                + " ON CONFLICT (worker_id, hold_id) DO UPDATE SET is_held = true, seen_at = EXCLUDED.seen_at")) {
            ps.setString(1, status.workerId());
            ps.setArray(2, c.createArrayOf("text", status.holds().toArray()));
            ps.executeUpdate();
        }
    }

    /**
     * With a worker goes its list. A row that is still held stays with its worker: it may show a lost run. A row that left stays,
     * and its worker with it, for as long as its command is open: without it the command would look like one that no
     * worker took yet, and take a slot again. A silent worker goes, with the rows that it still held, when no
     * command that it listed is open.
     */
    private static void forget(Connection c) throws SQLException {
        for (String old : List.of(
                "DELETE FROM run_worker_hold h WHERE NOT h.is_held AND h.seen_at < now() - make_interval(secs => ?) AND NOT " + IS_OPEN,
                "DELETE FROM run_worker w WHERE w.seen_at < now() - make_interval(secs => ?)"
                        + " AND NOT EXISTS (SELECT 1 FROM run_worker_hold h WHERE h.worker_id = w.worker_id AND " + IS_OPEN + ")")) {
            try (PreparedStatement ps = c.prepareStatement(old)) {
                ps.setLong(1, FORGET_AFTER.toSeconds());
                ps.executeUpdate();
            }
        }
    }

    /**
     * Whether this worker can make the image of a check with tools. A worker of an older version does not read the images
     * of a check at all: it would run the check in the agent image.
     *
     * @param workerId null when any worker can get the check, and then every worker at work must be able to
     */
    static boolean canMakeImages(Connection c, String workerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) > 0 AND coalesce(bool_and(tool_images IS NOT NULL), false) FROM run_worker"
                        + " WHERE (worker_id = ? OR ?) AND build_slots > 0 AND NOT is_stopped"
                        + " AND seen_at > now() - make_interval(secs => ?)")) {
            ps.setString(1, workerId);
            ps.setBoolean(2, workerId == null);
            ps.setLong(3, FactorySlots.WORKER_SILENCE.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * How the workers that take builds now make the image of a check with tools. A worker that does not say it is of an
     * older version and cannot: it is left out, so an empty answer means that no worker can.
     */
    public Set<ToolImages> toolImagesAtWork() {
        Set<ToolImages> said = EnumSet.noneOf(ToolImages.class);
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT DISTINCT tool_images FROM run_worker WHERE tool_images IS NOT NULL AND build_slots > 0"
                        + " AND NOT is_stopped AND seen_at > now() - make_interval(secs => ?)")) {
            ps.setLong(1, FactorySlots.WORKER_SILENCE.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    said.add(ToolImages.valueOf(rs.getString(1)));
                }
            }
            return said;
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    /**
     * What each of these workers said last, in a fixed order.
     *
     * @param counted the workers of {@link FactorySlots#usage(Connection)} on the same snapshot
     */
    static List<Seen> seen(Connection c, List<WorkerLoad> counted) throws SQLException {
        List<Seen> seen = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT arm, build_slots, seen_at FROM run_worker WHERE worker_id = ANY(?) ORDER BY arm, worker_id")) {
            ps.setArray(1, c.createArrayOf("text", counted.stream().map(WorkerLoad::workerId).toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seen.add(new Seen(WorkerStatusText.arm(rs.getString(1)), rs.getInt(2), rs.getTimestamp(3).toInstant()));
                }
            }
        }
        return seen;
    }
}
