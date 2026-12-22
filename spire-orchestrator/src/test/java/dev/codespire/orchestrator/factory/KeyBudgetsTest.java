package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.KeyBudgets.KeyBudget;
import dev.codespire.orchestrator.factory.ProviderKeys.KeyInput;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a key spent since its last reset, read from the ledger the budget is measured by. */
@QuarkusTest
class KeyBudgetsTest {

    private static final int IN_THIS_PERIOD = 0;

    /** Longer than any month, so it is before the last reset on every day of the year. */
    private static final int BEFORE_THE_LAST_RESET = 40;

    @Inject
    ProviderKeys keys;

    @Inject
    DataSource dataSource;

    private final UUID provider = UUID.randomUUID();

    /** One ledger row; a null cost is a call with no price. */
    private record Charge(String call, String tokenType, Long cost, int daysAgo) {
    }

    @BeforeEach
    void aProvider() throws SQLException {
        sql("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-budget', 'openai', 'https://TEST-budget.example.test/v1', TRUE, FALSE)", provider);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        sql("DELETE FROM llm_charge WHERE subject_id = ?", subject());
        sql("DELETE FROM harness_credential WHERE provider_id = ?", provider);
        sql("DELETE FROM llm_provider WHERE id = ?", provider);
    }

    /** A call with no price is counted, not guessed, and once although it has two rows. */
    @Test
    void theBudgetCountsThisKeysChargesOfThisPeriod() throws SQLException {
        UUID key = key(300L);
        assertEquals(0, budget(key).spentMillicents());
        assertFalse(budget(key).reached());

        charge(key, new Charge("a", "INPUT", 100L, IN_THIS_PERIOD));
        charge(key, new Charge("b", "INPUT", null, IN_THIS_PERIOD));
        charge(key, new Charge("b", "OUTPUT", null, IN_THIS_PERIOD));
        charge(key, new Charge("c", "INPUT", 5_000L, BEFORE_THE_LAST_RESET));
        charge(key(null), new Charge("d", "INPUT", 7_000L, IN_THIS_PERIOD));

        assertEquals(100, budget(key).spentMillicents());
        assertEquals(1, budget(key).unpricedCalls());
        assertFalse(budget(key).reached());

        charge(key, new Charge("a", "OUTPUT", 200L, IN_THIS_PERIOD));

        KeyBudget reached = budget(key);
        assertEquals(300L, reached.limitMillicents());
        assertEquals(300, reached.spentMillicents());
        assertTrue(reached.reached(), "a budget is reached at its limit, not only above it");
        assertTrue(reached.periodStart().isBefore(reached.resetsAt()));
    }

    @Test
    void aKeyWithNoBudgetReachesNone() throws SQLException {
        UUID key = key(null);
        charge(key, new Charge("a", "INPUT", 100L, IN_THIS_PERIOD));

        assertNull(budget(key).limitMillicents());
        assertEquals(1, budget(key).resetDay());
        assertEquals(100, budget(key).spentMillicents());
        assertFalse(budget(key).reached());
    }

    private UUID key(Long budgetMillicents) {
        return keys.add(provider, new KeyInput("TEST-budget-" + UUID.randomUUID(), "TEST-key", budgetMillicents, null))
                .orElseThrow().id();
    }

    private KeyBudget budget(UUID key) {
        return keys.get(provider, key).orElseThrow().budget();
    }

    private String subject() {
        return "TEST-budget-" + provider;
    }

    private void charge(UUID key, Charge charge) throws SQLException {
        boolean priced = charge.cost() != null;
        sql("INSERT INTO llm_charge (id, subject_id, call_ref, kind, model, pricing_mode, token_type, tokens,"
                        + " rate_millicents_per_million, cost_millicents, credential_ref, priced_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, 'REVIEW', 'TEST-model', ?, ?, 1, CAST(? AS bigint),"
                        + " CAST(? AS bigint), ?, now() - make_interval(days => ?))",
                subject(), subject() + "|" + charge.call(), priced ? "METERED" : "UNKNOWN", charge.tokenType(),
                priced ? 1L : null, charge.cost(), key.toString(), charge.daysAgo());
    }

    private void sql(String statement, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
