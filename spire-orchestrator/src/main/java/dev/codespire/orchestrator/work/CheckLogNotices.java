package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import javax.sql.DataSource;

/** The latest {@link CheckLogNotice} of an item's generation (V157). Sizes only: no check name and no log text. */
@ApplicationScoped
public class CheckLogNotices {
    @Inject DataSource dataSource;

    /**
     * What the latest read of the checks found, in the transaction of its decision. Logs that all fit remove an older
     * notice. Null, when no log was fetched, removes only another head's: nothing new is known of this one.
     */
    static void record(Connection c, WorkItemEvent item, CheckLogNotice notice) throws SQLException {
        if (notice == null) {
            forget(c, item, item.progress().execution().head());
            return;
        }
        if (notice.oversized() == 0) {
            forget(c, item, null);
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_check_log_notice(work_item_id,generation,head_commit,limit_kib,logs,oversized,largest_bytes)
                VALUES (?,?,?,?,?,?,?)
                ON CONFLICT (work_item_id,generation) DO UPDATE SET head_commit=excluded.head_commit, limit_kib=excluded.limit_kib,
                    logs=excluded.logs, oversized=excluded.oversized, largest_bytes=excluded.largest_bytes, read_at=now()
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, notice.head());
            ps.setInt(4, notice.limitKib());
            ps.setInt(5, notice.logs());
            ps.setInt(6, notice.oversized());
            if (notice.largestBytes() == null) ps.setNull(7, Types.BIGINT);
            else ps.setLong(7, notice.largestBytes());
            ps.executeUpdate();
        }
    }

    /** @param keptHead the head whose notice stays; null removes any */
    private static void forget(Connection c, WorkItemEvent item, String keptHead) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_check_log_notice"
                + " WHERE work_item_id=? AND generation=? AND head_commit IS DISTINCT FROM ?")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, keptHead);
            ps.executeUpdate();
        }
    }

    /** Null when every log of the latest read fitted. */
    CheckLogNotice find(String itemId, long generation) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT head_commit,limit_kib,logs,oversized,largest_bytes"
                     + " FROM work_check_log_notice WHERE work_item_id=? AND generation=?")) {
            ps.setString(1, itemId);
            ps.setLong(2, generation);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new CheckLogNotice(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                        rs.getObject(5, Long.class)) : null;
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
