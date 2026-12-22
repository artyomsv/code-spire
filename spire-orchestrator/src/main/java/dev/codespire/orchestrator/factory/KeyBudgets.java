package dev.codespire.orchestrator.factory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;

/**
 * What an API key spent since its last reset, beside its budget. The ledger names a call's key in
 * {@code llm_charge.credential_ref}, reviews and runs alike, and a seat's charges name the seat, so they never count
 * here.
 */
public final class KeyBudgets {

    /** The columns {@link #read} needs; add {@link #SPENT} to the FROM clause. {@code k} is {@code harness_credential}. */
    static final String COLUMNS = """
            k.budget_millicents, k.budget_reset_day, spent.spent_millicents, spent.unpriced_calls,
            key_budget_start(k.budget_reset_day, now()) AS period_start,
            key_budget_next(k.budget_reset_day, now()) AS resets_at
            """;

    /** What the key's charges of this period cost. A call with no price adds nothing. */
    private static final String SUM = "CAST(COALESCE(SUM(c.cost_millicents), 0) AS bigint)";

    /** Archived charges count too: archiving a review must not give budget back. */
    private static final String CHARGES = """
             FROM llm_charge c
             WHERE c.credential_ref = CAST(k.id AS text)
               AND c.priced_at >= key_budget_start(k.budget_reset_day, now())
            """;

    /** One call is several ledger rows, one for each token type, so unpriced calls are counted by their reference. */
    static final String SPENT = " CROSS JOIN LATERAL (SELECT " + SUM + " AS spent_millicents,"
            + " CAST(COUNT(DISTINCT c.call_ref) FILTER (WHERE c.cost_millicents IS NULL) AS int) AS unpriced_calls"
            + CHARGES + ") spent ";

    /**
     * Whether the key spent its budget, as a condition on {@code k}: true or false, never null. Never true for a key
     * with no budget, whose charges are then not read, nor for a seat, which costs nothing.
     */
    static final String REACHED = "(k.auth_mode = 'API_KEY' AND k.budget_millicents IS NOT NULL"
            + " AND k.budget_millicents <= (SELECT " + SUM + CHARGES + "))";

    /**
     * @param limitMillicents null when the key has no budget
     * @param spentMillicents never null: a ledger that cannot be read fails the request
     * @param unpricedCalls   calls of this period with no price, which the budget cannot see
     */
    public record KeyBudget(Long limitMillicents, int resetDay, long spentMillicents, int unpricedCalls,
                            Instant periodStart, Instant resetsAt, boolean reached) {
    }

    private KeyBudgets() {
    }

    /**
     * The one sentence of a call refused for its keys' budgets.
     *
     * @param key whose keys, in the singular, such as {@code "key of LLM provider 'x'"}
     */
    public static String everyKeyReached(String key, Instant resetsAt) {
        return "Every " + key + " has reached its budget. " + startsAgain(resetsAt);
    }

    /** When budget returns, and what to do before that. A date and never a countdown: the attention panel shows it. */
    public static String startsAgain(Instant resetsAt) {
        return "The first budget starts again on " + SeatSentences.utc(resetsAt) + ". Raise a budget to continue.";
    }

    static KeyBudget read(ResultSet rs) throws SQLException {
        Long limit = rs.getObject("budget_millicents", Long.class);
        long spent = rs.getLong("spent_millicents");
        return new KeyBudget(limit, rs.getInt("budget_reset_day"), spent, rs.getInt("unpriced_calls"),
                rs.getTimestamp("period_start").toInstant(), rs.getTimestamp("resets_at").toInstant(),
                limit != null && spent >= limit);
    }
}
