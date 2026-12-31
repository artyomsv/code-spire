package dev.codespire.runworker;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;

/** A build can be released on any worker. Only a committed release ends its local log protection. */
final class ReleasedBuildSecrets {
    private static final int TIMEOUT_SECONDS = 5;
    private static final String RELEASED =
            "SELECT run_id FROM runworker.work_run WHERE run_id = ANY(?) AND released_at IS NOT NULL";

    private ReleasedBuildSecrets() {
    }

    static void forgetReleased(DataSource source, Set<String> candidates) {
        if (candidates.isEmpty()) return;

        List<String> released;
        try {
            released = readReleased(source, candidates);
        } catch (SQLException | RuntimeException unavailable) {
            // Even a partial read or failed close leaves every entry protected until the next heartbeat.
            return;
        }
        released.forEach(LiveSecrets::forgetBuild);
    }

    private static List<String> readReleased(DataSource source, Set<String> candidates) throws SQLException {
        try (Connection connection = source.getConnection();
                PreparedStatement query = connection.prepareStatement(RELEASED)) {
            query.setQueryTimeout(TIMEOUT_SECONDS);
            Array ids = connection.createArrayOf("text", candidates.toArray());
            try {
                query.setArray(1, ids);
                return collect(query);
            } finally {
                ids.free();
            }
        }
    }

    private static List<String> collect(PreparedStatement query) throws SQLException {
        List<String> released = new ArrayList<>();
        try (ResultSet rows = query.executeQuery()) {
            while (rows.next()) released.add(rows.getString(1));
        }
        return released;
    }
}
