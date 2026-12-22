package dev.codespire.orchestrator.factory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * How much of the harness credential pool can serve a run right now.
 *
 * <p><b>One definition of "selectable", because three had already drifted.</b> The predicate lived in
 * the selector's {@code WHERE}, inverted across the diagnosis query's {@code FILTER} clauses, and
 * again in the attention row's own SQL in another file — and a review found the drift live rather
 * than hypothetical: the attention row correctly reported that a mixed pool contained permanently
 * refused members while the dispatch refusal told the same operator that every credential was merely
 * rate limited, and to retry. That is the shape {@code SpendGate} exists to prevent, arriving one
 * table over.
 *
 * @param members  enabled members, whatever their state
 * @param rejected enabled members the provider refused; nothing but an operator brings these back
 * @param resting  enabled members waiting out a rate limit; these return on their own
 * @param returnsAt the earliest moment a resting member becomes selectable, or null when none rests
 * @param overBudget enabled API keys that spent their budget; these return at their reset, or when it is raised
 * @param resetsAt  the earliest reset of a key over its budget, or null when none is
 * @param waiting  enabled API keys whose provider has another address than they were accepted at; a check at the new
 *                 address brings one back, and so does the old address
 */
public record PoolHealth(int members, int rejected, int resting, Instant returnsAt, int overBudget, Instant resetsAt,
                         int waiting) {

    /**
     * The one predicate. Everything that asks about this pool asks through this query.
     *
     * <p>{@code members = rejected + waiting + resting + over_budget} is exactly the exhausted condition: a member
     * in none of the four states is selectable, so if the counts agree there is nothing to hand out.
     * Deriving exhaustion that way rather than counting it separately is what keeps the selector and
     * every reader from disagreeing about what "exhausted" means.
     *
     * <p>Each member has one state: refused before all others, because only an operator ends it, and waiting for a check
     * next, because time does not end that either. A key that both rests and is over its budget has the state that ends
     * last, so no answer promises it back too early.
     */
    private static final String COUNTS = """
            SELECT count(*)                                                           AS members,
                   count(*) FILTER (WHERE state.label = 'REJECTED')                   AS rejected,
                   count(*) FILTER (WHERE state.label = 'RESTING')                    AS resting,
                   min(k.rate_limited_until) FILTER (WHERE state.label = 'RESTING')   AS returns_at,
                   count(*) FILTER (WHERE state.label = 'OVER_BUDGET')                AS over_budget,
                   min(budget.resets_at) FILTER (WHERE state.label = 'OVER_BUDGET')   AS resets_at,
                   count(*) FILTER (WHERE state.label = 'WAITING')                    AS waiting
              FROM harness_credential k
              LEFT JOIN llm_provider p ON p.id = k.provider_id
             CROSS JOIN LATERAL (
                   SELECT\s""" + KeyBudgets.REACHED + """
             AS reached, key_budget_next(k.budget_reset_day, now()) AS resets_at
                   -- Keeps the ledger sum to one read for each key: each use below would repeat it.
                   OFFSET 0) budget
             CROSS JOIN LATERAL (
                   SELECT CASE WHEN k.rejected_at IS NOT NULL THEN 'REJECTED'
                               WHEN k.auth_mode = 'API_KEY' AND NOT (\s""" + UsableKeys.AT_ACCEPTED_ADDRESS + """
            ) THEN 'WAITING'
                               WHEN k.rate_limited_until > now()
                                    AND NOT (budget.reached AND budget.resets_at >= k.rate_limited_until) THEN 'RESTING'
                               WHEN budget.reached THEN 'OVER_BUDGET'
                               ELSE 'USABLE' END AS label) state
            """;

    /**
     * The API keys a pick may read. The same boundary the picks draw: this explains why a call found nothing, so it
     * must count exactly what the call could have been given.
     */
    private static final String KEYS = " WHERE k.enabled AND " + UsableKeys.OF_SWITCHED_ON_PROVIDER;

    /** The boundary of a harness run's pick: keys at the vendor's own API, of the harness's vendor. */
    private static final String KIND_SQL = COUNTS + KEYS + " AND " + UsableKeys.AT_VENDOR_HOST
            + " AND (CAST(? AS text) IS NULL OR k.type = CAST(? AS text))";

    private static final String PROVIDER_SQL = COUNTS + KEYS + " AND k.provider_id = ?";

    /** The same counts over the signed-in seats the selector may hand out for one harness. */
    private static final String SEATS_SQL = COUNTS + """
             -- The boundary of selectSubscription: a seat whose account is unknown is never handed out.
             WHERE k.enabled AND k.auth_mode = 'SUBSCRIPTION' AND k.type = ? AND k.account_ref IS NOT NULL
            """;

    /**
     * What a harness run could be paid with, for one key kind ({@code harness_credential.type}) or for every kind
     * when it is empty.
     */
    public static PoolHealth read(Connection c, Optional<String> kind) throws SQLException {
        String type = kind.orElse(null);
        try (PreparedStatement ps = c.prepareStatement(KIND_SQL)) {
            ps.setString(1, type);
            ps.setString(2, type);
            return counts(ps);
        }
    }

    /** The health of one LLM provider's own keys. */
    public static PoolHealth readProvider(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(PROVIDER_SQL)) {
            ps.setObject(1, providerId);
            return counts(ps);
        }
    }

    /** The pool's health for the seats of one harness. */
    public static PoolHealth readSeats(Connection c, String harness) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SEATS_SQL)) {
            ps.setString(1, harness);
            return counts(ps);
        }
    }

    private static PoolHealth counts(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return new PoolHealth(0, 0, 0, null, 0, null, 0);
            }
            return new PoolHealth(rs.getInt("members"), rs.getInt("rejected"), rs.getInt("resting"),
                    instant(rs, "returns_at"), rs.getInt("over_budget"), instant(rs, "resets_at"),
                    rs.getInt("waiting"));
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    /** The key kinds of the enabled API keys a harness run may use, so each can be read on its own. */
    public static List<String> kinds(Connection c) throws SQLException {
        List<String> kinds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT k.type FROM harness_credential k"
                + " JOIN llm_provider p ON p.id = k.provider_id" + KEYS + " AND " + UsableKeys.AT_VENDOR_HOST
                + " ORDER BY k.type");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                kinds.add(rs.getString(1));
            }
        }
        return kinds;
    }

    /** The harnesses that have a signed-in seat enabled, so each can be read on its own. */
    public static List<String> seatHarnesses(Connection c) throws SQLException {
        List<String> harnesses = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT DISTINCT type FROM harness_credential
                 WHERE enabled AND auth_mode = 'SUBSCRIPTION' AND account_ref IS NOT NULL ORDER BY type
                """); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                harnesses.add(rs.getString(1));
            }
        }
        return harnesses;
    }

    /** Nothing can be handed out: every enabled member is refused, waiting for a check, resting or over its budget. */
    public boolean exhausted() {
        return members > 0 && rejected + waiting + resting + overBudget >= members;
    }

    /**
     * Nothing was selectable — say which of the five reasons, in the order that decides the action. This is the
     * only place that orders them:
     *
     * <ol>
     *   <li>No enabled member: {@code Empty}. A switched-off provider's keys are not members, so it reads the same.
     *   <li>A member that returns on its own: the one that returns first names the answer, {@code OverBudget} for
     *       its reset and {@code Resting} for its rate limit; at the same moment, {@code Resting}.
     *   <li>A member that waits for a check at its provider's new address: {@code AddressChanged}. One act of an
     *       operator brings it back, so it is said before the refused ones.
     *   <li>Every member is refused: {@code AllRejected}.
     * </ol>
     *
     * <p>If ANY member is resting, the pool recovers on its own and the honest answer names the time AND how many
     * will not return with it. Only when none returns does "every member is rejected" become the whole story.
     *
     * <p>The last branch is the transient race — a rate limit expiring, or a rejection being cleared,
     * between the selecting statement and this one. It answers {@code Resting(now)} rather than
     * {@code Empty}, because "no harness credential is configured" is precisely the wrong sentence
     * for an operator who has several, and it is the sentence this method's own design set out to
     * avoid.
     */
    HarnessCredentialPool.Selection whyNothingIsAvailable() {
        if (members == 0) {
            return new HarnessCredentialPool.Selection.Empty();
        }
        if (resetsAt != null && (returnsAt == null || resetsAt.isBefore(returnsAt))) {
            return new HarnessCredentialPool.Selection.OverBudget(resetsAt);
        }
        if (returnsAt != null) {
            return new HarnessCredentialPool.Selection.Resting(returnsAt, rejected);
        }
        if (waiting > 0) {
            return new HarnessCredentialPool.Selection.AddressChanged(waiting);
        }
        if (rejected == members) {
            return new HarnessCredentialPool.Selection.AllRejected(rejected);
        }
        return new HarnessCredentialPool.Selection.Resting(Instant.now(), rejected);
    }

    /**
     * The half of an exhausted pool that will never come back on its own, as a sentence fragment.
     *
     * <p>Empty when nothing is refused. Written once because both the dispatch refusal and the
     * attention row need it and only one of them used to say it — an operator told "every credential
     * is rate limited, retry then" would wait for keys that are permanently dead.
     */
    public String permanentlyLostHalf() {
        return rejected == 0 ? ""
                : " " + rejected + " of them were refused outright and will not come back without a new key.";
    }
}
