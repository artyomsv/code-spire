package dev.codespire.runworker;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/** Which finished builds the retention sweep may release: the reads of {@link HeldRetention}. */
@ApplicationScoped
public class HeldReleases {
    /** No build in progress starts from the row: a retry reads the bundles of the run it starts from. */
    private static final String NOTHING_STARTS_FROM_IT = """
            NOT EXISTS (SELECT 1 FROM runworker.work_run s WHERE s.start_from_run_id=w.run_id AND s.state='building')
            """;

    @Inject
    DataSource dataSource;

    @Inject
    WorkRunStore store;

    @Inject
    RunHost host;

    /**
     * Finished builds whose kept work can no longer be published and has outlived {@code retention}: at most 20, the
     * least recently looked at first, each stamped as looked at now. A build that waits for a removal, that was released,
     * that never got as far as creating a unit, that another host holds, or that a build in progress starts from, is
     * never among them. One whose disk was dropped is on no host any more. Nothing writes {@code updated_at} on a finished
     * row, so it is when the build ended.
     */
    public List<WorkRunStore.Held> due(Duration retention) {
        List<WorkRunStore.Held> held = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                WITH due AS (
                    SELECT w.run_id FROM runworker.work_run w
                    WHERE w.state='finished' AND NOT w.release_pending AND w.released_at IS NULL
                        AND w.unit_spec IS NOT NULL AND w.updated_at < now() - (? * interval '1 second') AND
                """ + HeldHosts.MAY_BE_RECORDED_GONE + " AND " + NOTHING_STARTS_FROM_IT + """
                    ORDER BY w.release_checked_at NULLS FIRST,w.updated_at LIMIT 20 FOR UPDATE SKIP LOCKED)
                UPDATE runworker.work_run w SET release_checked_at=now() FROM due WHERE w.run_id=due.run_id RETURNING w.*
                """)) {
            ps.setLong(1, retention.toSeconds());
            nameTheHost(ps, 2);
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    held.add(store.read(rows));
                }
            }
        } catch (SQLException e) {
            throw unreadable(e);
        }
        return List.copyOf(held);
    }

    /**
     * Asked again for one row, just before its work is removed: a sweep removes up to 20 units one after another, and
     * a retry may have claimed a build that starts from this one since the list was read.
     */
    public boolean stillDue(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run w SET release_checked_at=now()
                WHERE w.run_id=? AND w.state='finished' AND NOT w.release_pending AND w.released_at IS NULL AND
                """ + HeldHosts.MAY_BE_RECORDED_GONE + " AND " + NOTHING_STARTS_FROM_IT)) {
            ps.setString(1, runId);
            nameTheHost(ps, 2);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw unreadable(e);
        }
    }

    /** The parameters of {@link HeldHosts#MAY_BE_RECORDED_GONE}. */
    private void nameTheHost(PreparedStatement ps, int first) throws SQLException {
        ps.setString(first, host.id());
        ps.setString(first + 1, host.armOfUnnamed());
        ps.setString(first + 2, host.armOfDropped());
    }

    private static IllegalStateException unreadable(SQLException e) {
        return new IllegalStateException("The builds due for release could not be read", e);
    }
}
