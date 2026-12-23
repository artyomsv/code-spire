package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/** The last status of each run worker. {@link FactorySlots} reads the slots of the ones seen lately. */
@ApplicationScoped
public class RunWorkers {

    /** A worker's id is new at each start, so the old ones are removed. */
    static final Duration FORGET_AFTER = Duration.ofHours(24);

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
     */
    void keep(RunWorkerStatus status) {
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO run_worker (worker_id, arm, build_slots, sequence, seen_at) VALUES (?, ?, ?, ?, now())
                    ON CONFLICT (worker_id) DO UPDATE
                       SET arm = EXCLUDED.arm, build_slots = EXCLUDED.build_slots, sequence = EXCLUDED.sequence,
                           seen_at = EXCLUDED.seen_at
                     WHERE run_worker.sequence < EXCLUDED.sequence
                    """)) {
                ps.setString(1, status.workerId());
                ps.setString(2, status.arm());
                ps.setInt(3, status.buildSlots());
                ps.setLong(4, status.sequence());
                if (ps.executeUpdate() == 0) {
                    return;
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM run_worker WHERE seen_at < now() - make_interval(secs => ?)")) {
                ps.setLong(1, FORGET_AFTER.toSeconds());
                ps.executeUpdate();
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    /** The workers whose slots {@link FactorySlots} counts, in a fixed order. */
    List<Seen> seenLately() {
        List<Seen> seen = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT arm, build_slots, seen_at FROM run_worker WHERE seen_at > now() - make_interval(secs => ?)"
                        + " ORDER BY arm, worker_id")) {
            ps.setLong(1, FactorySlots.WORKER_SILENCE.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seen.add(new Seen(rs.getString(1), rs.getInt(2), rs.getTimestamp(3).toInstant()));
                }
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return seen;
    }
}
