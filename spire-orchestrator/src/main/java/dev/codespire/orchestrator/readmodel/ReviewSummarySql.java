package dev.codespire.orchestrator.readmodel;

/**
 * A reviews-list row's columns over {@code review_status rs}, with the ledger figures and the check counts of a
 * waiting or skipped review; the caller adds the WHERE.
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
     * The wait whose check counts the row shows: the one on the row's own head, in the state the row's status names.
     * A run that started keeps its wait, whose counts say nothing about the review. A skip happens once every check
     * finished, so a skipped run with unfinished counts (its process died before it stored them) shows none.
     */
    private static final String SHOWN_WAIT = " LEFT JOIN review_checks_wait cw ON cw.review_id = rs.review_id"
            + " AND cw.head_commit = rs.commit_sha"
            + " AND ((rs.status = 'waiting_for_checks' AND cw.state = 'waiting')"
            + " OR (rs.status = 'skipped' AND cw.state IN ('skipping', 'skipped', 'reviving')"
            + " AND cw.checks_done = cw.checks_total))";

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
            + " cw.checks_done, cw.checks_failed, cw.checks_total, cw.checks_scope,"
            + " (cw.state = 'waiting' AND cw.conflicting IS TRUE) AS waits_on_conflict,"
            + " seat.*"
            + " FROM review_status rs"
            + SHOWN_WAIT
            + " CROSS JOIN LATERAL (SELECT " + SeatCost.COLUMNS + LIVE_CHARGES + ") seat";

    private ReviewSummarySql() {
    }
}
