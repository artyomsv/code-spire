package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.port.PullRequestLander.CheckScope;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * How many of a head's checks finished and failed, out of all the checks its review waits for (V140).
 *
 * @param done   checks that finished, the failed ones included
 * @param failed finished checks that did not pass; at most {@code PullRequestLander.MAX_FAILED_CHECKS}, which then
 *               means "that many or more"
 * @param total  the checks counted, a required check that has not reported included (V151)
 * @param scope  the set counted: the required checks, or all of them (chosen, or because none is required); null when
 *               not known (counts stored before V151), so the list names no set
 */
public record CheckCounts(int done, int failed, int total, CheckScope scope) {

    /** Counts whose set is not known. */
    public CheckCounts(int done, int failed, int total) {
        this(done, failed, total, null);
    }

    /** The joined wait's counts, or null when the review has none to show. */
    static CheckCounts read(ResultSet rs) throws SQLException {
        int total = rs.getInt("checks_total");
        if (rs.wasNull()) return null;
        String scope = rs.getString("checks_scope");
        return new CheckCounts(rs.getInt("checks_done"), rs.getInt("checks_failed"), total,
                scope == null ? null : CheckScope.valueOf(scope));
    }
}
