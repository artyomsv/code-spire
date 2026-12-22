package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each key kind is its own pool (harness reviews 3b): Claude Code pays only with Anthropic keys and Codex only with
 * OpenAI ones, so a spent kind blocks its own harness while the other still runs, and the row says which.
 */
@QuarkusTest
class RunAttentionRowsKindTest {

    @Inject
    RunAttentionRows attention;

    @Inject
    DataSource dataSource;

    private static final List<String> OTHER_KEY_CODES = List.of("HARNESS_POOL_EXHAUSTED", "CREDENTIAL_REJECTED");

    private final List<UUID> added = new ArrayList<>();

    @BeforeEach
    void onlyOurMembers() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    @AfterEach
    void deleteOurMembers() {
        TestPoolKeys.forgetSpending(dataSource);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM harness_credential WHERE id = ?")) {
            for (UUID id : added) {
                ps.setObject(1, id);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cleanup failed", e);
        }
        added.clear();
    }

    private UUID member(String kind) {
        UUID id = TestPoolKeys.add("TEST-attention-" + kind + "-" + UUID.randomUUID(), kind, "TEST-agent-key-" + kind);
        added.add(id);
        return id;
    }

    @Test
    void aSpentKindRaisesAttentionBesideAHealthyOne() throws SQLException {
        TestPoolKeys.markRejected(member("anthropic"));
        TestPoolKeys.markRejected(member("anthropic"));
        member("openai");

        List<AttentionView> rows = poolRows();

        assertEquals(1, rows.size(), rows.toString());
        AttentionView row = rows.getFirst();
        assertEquals("anthropic", row.subject(), "the row names the spent kind");
        assertTrue(row.message().contains("anthropic"), row.message());
        assertFalse(row.message().contains("no factory run can start"),
                "an OpenAI key still serves, so runs paid by it still start: " + row.message());
    }

    /** One cause is one row: the provider's own, a warning that links to where the budget is raised. */
    @Test
    void aKindOverItsBudgetHasOnlyItsProvidersRow() throws SQLException {
        TestPoolKeys.spendBudget(dataSource, member("openai"));
        TestPoolKeys.markRejected(member("openai"));

        assertEquals(List.of(), poolRows());
        List<AttentionView> budget = budgetRows();
        assertEquals(1, budget.size(), budget.toString());
        assertEquals(AttentionView.Severity.WARNING, budget.getFirst().severity());
    }

    /** "Every key was refused" is wrong for it: the provider's own row says what to press. */
    @Test
    void aKindWithAKeyThatWaitsForACheckHasOnlyItsProvidersRow() throws SQLException {
        UUID waiting = member("openai");
        sql("UPDATE harness_credential SET base_url = 'https://TEST-gateway.example.test' WHERE id = '" + waiting + "'");
        TestPoolKeys.markRejected(member("openai"));

        assertEquals(List.of(), poolRows());
        assertEquals(1, providerRows(ProviderKeyAttentionRows.ADDRESS_CODE).size());
    }

    /** It has no row, but it serves no run either, so the other kind's row still says that none can start. */
    @Test
    void aKindOverItsBudgetStillCountsWhenNothingServes() throws SQLException {
        TestPoolKeys.spendBudget(dataSource, member("openai"));
        TestPoolKeys.markRejected(member("anthropic"));

        List<AttentionView> rows = poolRows();

        assertEquals(1, rows.size(), rows.toString());
        assertEquals("anthropic", rows.getFirst().subject());
        assertTrue(rows.getFirst().message().contains("no factory run can start"), rows.getFirst().message());
    }

    /** The kind's row says that every key was refused, so no key has a row of its own beside it. */
    @Test
    void aSpentKindSpeaksForItsRefusedKeys() throws SQLException {
        TestPoolKeys.markRejected(member("anthropic"));

        assertEquals(1, poolRows().size());
        assertEquals(List.of(), refusedKeyRows());

        member("anthropic");
        assertEquals(List.of(), poolRows());
        assertEquals(1, refusedKeyRows().size(), "one key still serves, so only the refused one is left to say");
    }

    /** Reviews use the provider too, so its own row says that no key can pay: one refused key is one row. */
    @Test
    void aKindWhoseProviderReviewsUseHasOnlyItsProvidersRow() throws SQLException {
        UUID dead = member("openai");
        TestPoolKeys.markRejected(dead);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE llm_provider SET is_default = FALSE WHERE is_default");
                s.executeUpdate("UPDATE llm_provider SET is_default = TRUE WHERE id ="
                        + " (SELECT provider_id FROM harness_credential WHERE id = '" + dead + "')");
                List<AttentionView> rows = new ArrayList<>();
                ProviderKeyAttentionRows.collect(c, rows);
                attention.collect(c, rows);
                RefusedKeyAttentionRows.collect(c, rows);
                assertTrue(rows.stream().anyMatch(r -> "PROVIDER_KEYS_UNAVAILABLE".equals(r.code())
                        && "TEST-pool-provider-openai".equals(r.subject())), rows.toString());
                assertTrue(rows.stream().noneMatch(r -> OTHER_KEY_CODES.contains(r.code())), rows.toString());
            } finally {
                c.rollback(); // the default provider belongs to other suites
                c.setAutoCommit(true);
            }
        }
    }

    /** Reviews use a provider with no key at all: that is another cause than the refused key of a second provider. */
    @Test
    void aReviewProviderWithNoKeyDoesNotHideTheSpentKind() throws SQLException {
        TestPoolKeys.markRejected(member("openai"));
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE llm_provider SET is_default = FALSE WHERE is_default");
                s.executeUpdate("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                        + " VALUES (gen_random_uuid(), 'TEST-attention-keyless', 'openai',"
                        + " provider_base_url('openai', ''), TRUE, TRUE)");
                List<AttentionView> rows = new ArrayList<>();
                ProviderKeyAttentionRows.collect(c, rows);
                attention.collect(c, rows);
                assertTrue(rows.stream().anyMatch(r -> "TEST-attention-keyless".equals(r.subject())), rows.toString());
                assertTrue(rows.stream().anyMatch(r -> RunAttentionRows.POOL_CODE.equals(r.code())), rows.toString());
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    private List<AttentionView> refusedKeyRows() throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            RefusedKeyAttentionRows.collect(c, rows);
        }
        return rows;
    }

    private List<AttentionView> budgetRows() throws SQLException {
        return providerRows(ProviderKeyAttentionRows.BUDGET_CODE);
    }

    private List<AttentionView> providerRows(String code) throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            ProviderKeyAttentionRows.collect(c, rows);
        }
        return rows.stream().filter(r -> code.equals(r.code())).toList();
    }

    private List<AttentionView> poolRows() throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            attention.collect(c, rows);
        }
        return rows.stream().filter(r -> RunAttentionRows.POOL_CODE.equals(r.code())).toList();
    }

    private void sql(String statement) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(statement);
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
