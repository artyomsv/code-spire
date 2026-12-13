package dev.codespire.orchestrator.readmodel;

/**
 * A reviews-list row's columns over {@code review_status rs}, with the ledger figures; the caller adds the WHERE.
 *
 * <p>The model names and lifetime cost come from the ledger (llm_charge). unpriced_calls counts distinct calls the
 * ledger could not price, so the UI can tell "zero spend" apart from "some calls have no known price yet". Every ledger
 * subquery excludes purged charges, not just the cost SUM: filtering one of them would leave a dead review's model
 * names and unpriced-call count leaking into the row of the PR that later reuses its review_id. The vendor (llm_type) is
 * not a subquery: a model may come from the catalog, which has no table. It is resolved in Java once per distinct
 * model, after the result set is closed.
 */
final class ReviewSummarySql {

    /** One review's live charges. */
    private static final String LIVE_CHARGES = """
            FROM llm_charge c
                 WHERE c.subject_kind = 'REVIEW' AND c.subject_id = rs.review_id AND c.archived_at IS NULL
            """;

    /** One charge, not an array of them all; the id settles two charges priced at the same instant. */
    private static final String NEWEST = " ORDER BY c.priced_at DESC, c.id DESC LIMIT 1)";

    /**
     * A payer with no call is not looked up. The two lookups have no index of their own on purpose: the totals below
     * already read every live charge of the review, so an index would save little and cost every charge write.
     */
    static final String SELECT = "SELECT rs.*,"
            + " (SELECT c.model " + LIVE_CHARGES + NEWEST + " AS model,"
            + " CASE WHEN seat.api_calls > 0 THEN"
            + " (SELECT c.model " + LIVE_CHARGES + " AND c.paid_by IS NULL" + NEWEST + " END AS api_model,"
            + " CASE WHEN seat.seat_calls > 0 THEN"
            + " (SELECT c.model " + LIVE_CHARGES + " AND c.paid_by IS NOT NULL" + NEWEST + " END AS seat_model,"
            + " COALESCE((SELECT SUM(c.cost_millicents) " + LIVE_CHARGES + "), 0) AS total_cost_millicents,"
            + " COALESCE((SELECT COUNT(DISTINCT c.call_ref) " + LIVE_CHARGES
            + " AND c.pricing_mode = 'UNKNOWN'), 0) AS unpriced_calls,"
            + " seat.*"
            + " FROM review_status rs"
            + " CROSS JOIN LATERAL (SELECT " + SeatCost.COLUMNS + LIVE_CHARGES + ") seat";

    private ReviewSummarySql() {
    }
}
