package dev.codespire.orchestrator.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * How many of a head's checks finished and failed, out of all the checks its review waits for (V140).
 *
 * @param done   checks that finished, the failed ones included
 * @param failed finished checks that did not pass; at most {@code PullRequestLander.MAX_FAILED_CHECKS}, which then
 *               means "that many or more"
 */
public record CheckCounts(int done, int failed, int total) {

    /** The joined wait's counts, or null when the review has none to show. */
    static CheckCounts read(ResultSet rs) throws SQLException {
        int total = rs.getInt("checks_total");
        return rs.wasNull() ? null : new CheckCounts(rs.getInt("checks_done"), rs.getInt("checks_failed"), total);
    }
}
