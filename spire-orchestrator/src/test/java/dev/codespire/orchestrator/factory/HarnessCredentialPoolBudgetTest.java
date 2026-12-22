package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A budget beside the pool's other states: what a key over budget says when it also rests, and that a seat has none. */
@QuarkusTest
class HarnessCredentialPoolBudgetTest {

    private static final String SEAT_HARNESS = "TEST-budget-harness";

    @Inject
    HarnessCredentialPool pool;

    @Inject
    SeatRestStore seats;

    @Inject
    DataSource dataSource;

    private final UUID provider = UUID.randomUUID();
    private UUID seat;

    @BeforeEach
    void aProviderAtTheVendor() throws SQLException {
        execute("UPDATE harness_credential SET enabled = FALSE WHERE auth_mode = 'API_KEY'");
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-budget-pool', 'openai', '', TRUE, FALSE)", provider);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        TestPoolKeys.forgetSpending(dataSource);
        execute("DELETE FROM harness_credential WHERE provider_id = ?", provider);
        execute("DELETE FROM llm_provider WHERE id = ?", provider);
        if (seat != null) {
            execute("DELETE FROM harness_credential WHERE id = ?", seat);
        }
    }

    @Test
    void aHarnessRunIsRefusedForTheBudgetToo() {
        UUID key = overBudget();

        assertEquals(new Selection.OverBudget(TestPoolKeys.resetOf(provider, key)), pool.select(Optional.of("openai")));
    }

    /** The key is back only when both have ended, so the one that ends last is the answer. */
    @Test
    void aKeyThatAlsoRestsHasTheStateThatEndsLast() {
        UUID key = overBudget();
        Instant reset = TestPoolKeys.resetOf(provider, key);

        TestPoolKeys.markRateLimited(key, Instant.now().plusSeconds(1));
        assertEquals(new Selection.OverBudget(reset), pool.selectForProvider(provider));

        Instant afterTheReset = reset.plus(Duration.ofDays(1));
        TestPoolKeys.markRateLimited(key, afterTheReset);
        assertEquals(new Selection.Resting(afterTheReset, 0), pool.selectForProvider(provider));
    }

    /** The other key returns within the hour. On the last hour of a month the reset can come first, hence the choice. */
    @Test
    void aRestingKeyThatReturnsBeforeTheResetNamesTheReason() {
        Instant reset = TestPoolKeys.resetOf(provider, overBudget());
        Instant returns = reset.minusSeconds(1);
        TestPoolKeys.markRateLimited(TestPoolKeys.addTo(provider, label(), "TEST-key"), returns);

        assertEquals(new Selection.Resting(returns, 0), pool.selectForProvider(provider));
    }

    @Test
    void aRefusedKeyIsNeverOverBudget() {
        TestPoolKeys.markRejected(overBudget());

        assertEquals(new Selection.AllRejected(1), pool.selectForProvider(provider));
    }

    /** No screen sets a seat's budget. A row that has one all the same, and a charge, still serves. */
    @Test
    void aSeatHasNoBudget() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            seat = pool.addSubscription(c, label(), SEAT_HARNESS, "{\"auth_mode\":\"TEST\",\"tokens\":{\"account_id\":\""
                    + label() + "\"}}");
        }
        TestPoolKeys.spendBudget(dataSource, seat);

        PoolHealth health = seats.seatHealth(SEAT_HARNESS);

        assertEquals(1, health.members());
        assertEquals(0, health.overBudget());
        assertTrue(pool.selectSubscription(SEAT_HARNESS).isPresent());
    }

    private UUID overBudget() {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");
        assertInstanceOf(Selection.Chosen.class, pool.selectForProvider(provider), "it pays until its budget is spent");
        TestPoolKeys.spendBudget(dataSource, key);
        return key;
    }

    private static String label() {
        return "TEST-budget-pool-" + UUID.randomUUID();
    }

    private void execute(String sql, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
