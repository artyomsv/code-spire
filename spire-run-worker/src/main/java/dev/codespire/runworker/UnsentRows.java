package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Set;

/**
 * Which stored answers one pass reads: some of any run, or all of the runs that it names. The names are in the question and not
 * asked of its answer: behind a broker that was away more rows can wait than one pass reads.
 *
 * <p>In another order each time, so a row that is always refused holds no other back.
 */
record UnsentRows(boolean isOfAnyRun, Set<String> runIds) {

    static final UnsentRows SOME = new UnsentRows(true, Set.of());

    static UnsentRows of(Collection<String> runIds) {
        return new UnsentRows(false, Set.copyOf(runIds));
    }

    /** @param select up to and with its condition, with no parameter of its own; its table has a {@code run_id} */
    PreparedStatement prepared(Connection c, String select) throws SQLException {
        if (isOfAnyRun) {
            return c.prepareStatement(select + " ORDER BY random() LIMIT 20");
        }
        PreparedStatement ps = c.prepareStatement(select + " AND run_id = ANY(?) ORDER BY random()");
        ps.setArray(1, c.createArrayOf("text", runIds.toArray()));
        return ps;
    }
}
