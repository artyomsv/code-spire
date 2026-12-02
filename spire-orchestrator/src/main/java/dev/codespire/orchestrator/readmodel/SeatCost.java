package dev.codespire.orchestrator.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * A review's seat-paid work beside its real cost: what it would have cost on an API key. Never spend, and never added
 * to {@code costMillicents}.
 *
 * @param seatCalls          distinct calls a subscription seat paid
 * @param apiCalls           every other distinct call
 * @param listCostMillicents the sum of the seat lines that have a list price
 * @param unlistedSeatCalls  seat calls with at least one line that has none, so the sum above is partial
 * @param unpricedApiCalls   the calls no seat paid that could not be priced, so the real total is partial
 */
public record SeatCost(int seatCalls, int apiCalls, long listCostMillicents, int unlistedSeatCalls,
                       int unpricedApiCalls) {

    /** The aggregates over {@code llm_charge c}; the list query and the single-row read share them. */
    static final String COLUMNS = """
            COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NOT NULL) AS seat_calls,
            COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NULL)     AS api_calls,
            COALESCE(SUM(c.list_cost_millicents), 0)                        AS seat_list_cost,
            COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NOT NULL
                                                 AND c.list_cost_millicents IS NULL) AS unlisted_seat_calls,
            COUNT(DISTINCT c.call_ref) FILTER (WHERE c.paid_by IS NULL
                                                 AND c.pricing_mode = 'UNKNOWN') AS unpriced_api_calls
            """;

    static SeatCost read(ResultSet rs) throws SQLException {
        return new SeatCost(rs.getInt("seat_calls"), rs.getInt("api_calls"), rs.getLong("seat_list_cost"),
                rs.getInt("unlisted_seat_calls"), rs.getInt("unpriced_api_calls"));
    }
}
