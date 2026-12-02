package dev.codespire.orchestrator.factory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The detail's token split, read on the projection's existing connection, and the one rule for which charge lines are a
 * run's, which the runs list shares.
 */
final class RunSpendReader {

    /**
     * The lines of {@code llm_charge c} that are the spend of {@code factory_run r}. A review run's call is charged once,
     * under its review (ReviewRunCharges), so it is found by that call's reference, {@code CallRefs.of}.
     */
    static final String CHARGES_OF_RUN = """
            c.archived_at IS NULL AND (
                 (r.review_call_slot IS NULL AND c.subject_kind = 'RUN' AND c.subject_id = r.run_id)
              OR (r.review_call_slot IS NOT NULL AND c.subject_kind = 'REVIEW' AND c.subject_id = r.review_id
                  AND c.call_ref = r.review_id || '|' || r.review_call_slot || '|' || r.kind))
            """;

    /** The seat half of both reads, over {@code llm_charge c}. */
    static final String SEAT_COLUMNS = """
            COUNT(c.paid_by) AS seat_lines,
            COUNT(*) FILTER (WHERE c.paid_by IS NOT NULL AND c.list_cost_millicents IS NULL) AS unlisted_lines,
            SUM(c.list_cost_millicents) AS list_cost
            """;

    private RunSpendReader() { }

    /** Null when no seat paid; unknown when any seat line has no list price. */
    static RunCost listCost(long seatLines, long unlistedLines, long listCost) {
        if (seatLines == 0) return null;
        return unlistedLines > 0 ? RunCost.unknown() : RunCost.of(listCost);
    }

    static RunSpend read(Connection connection, String runId) throws SQLException {
        String sql = """
                SELECT c.token_type, SUM(c.tokens) AS tokens, SUM(c.cost_millicents) AS cost,
                       COUNT(*) FILTER (WHERE c.cost_millicents IS NULL) AS unpriced,
                """ + SEAT_COLUMNS + """
                  FROM factory_run r JOIN llm_charge c ON
                """ + CHARGES_OF_RUN + """
                 WHERE r.run_id = ?
                 GROUP BY c.token_type
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, runId);
            try (var result = statement.executeQuery()) {
                Map<String, Long> tokens = new LinkedHashMap<>();
                long priced = 0;
                int unpriced = 0;
                long seatLines = 0;
                long unlisted = 0;
                long listed = 0;
                while (result.next()) {
                    tokens.put(result.getString("token_type"), result.getLong("tokens"));
                    // A NULL sum contributes zero to the priced SUBTOTAL only. The unpriced count
                    // below keeps this from becoming a known total, even for an all-unpriced run.
                    priced = Math.addExact(priced, result.getLong("cost"));
                    unpriced = Math.addExact(unpriced, result.getInt("unpriced"));
                    seatLines += result.getLong("seat_lines");
                    unlisted += result.getLong("unlisted_lines");
                    listed = Math.addExact(listed, result.getLong("list_cost"));
                }
                return new RunSpend(priced, unpriced, tokens, listCost(seatLines, unlisted, listed));
            }
        }
    }
}
