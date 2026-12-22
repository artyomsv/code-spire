package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.SeatSentences;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rows of a provider none of whose keys can pay: which of the three it is, and that nothing in a row moves. */
@QuarkusTest
class ProviderKeyAttentionRowsTest {

    @Inject
    AttentionQueries queries;

    @Inject
    HarnessCredentialPool pool;

    @Inject
    DataSource dataSource;

    private final UUID provider = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final String name = "TEST-attention-keys-" + provider;

    @BeforeEach
    void aProviderNoReviewUses() throws SQLException {
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, ?, 'openai', 'https://TEST-attention.example.test/v1', TRUE, FALSE)", provider, name);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        TestPoolKeys.forgetSpending(dataSource);
        execute("DELETE FROM repository WHERE id = ?", repository);
        execute("DELETE FROM harness_credential WHERE provider_id = ?", provider);
        execute("DELETE FROM llm_provider WHERE id = ?", provider);
    }

    /** One refused key beside it changes nothing: raising a budget still brings a key back. */
    @Test
    void aProviderOverBudgetIsAWarningWithTheDate() {
        UUID spent = key();
        TestPoolKeys.markRejected(key());
        TestPoolKeys.spendBudget(dataSource, spent);

        AttentionView row = onlyRow();

        assertEquals("KEY_BUDGET_REACHED", row.code());
        assertEquals(Severity.WARNING, row.severity());
        assertEquals("/settings/ai-providers", row.action());
        assertEquals("No API key of LLM provider '" + name + "' can be used now, and at least one has reached its budget."
                + " The first budget starts again on " + SeatSentences.utc(TestPoolKeys.resetOf(provider, spent))
                + ". Raise a budget to continue. Reviews and runs on these keys are refused.", row.message());
    }

    /** The bell pushes on every change of the list, so more spending must not change it. */
    @Test
    void moreSpendingDoesNotChangeTheRow() {
        UUID spent = key();
        TestPoolKeys.spendBudget(dataSource, spent);
        AttentionView before = onlyRow();

        TestPoolKeys.spendBudget(dataSource, spent);

        assertEquals(before, onlyRow());
    }

    @Test
    void oneKeyThatCanPayRaisesNothing() throws SQLException {
        reviewsUseIt();
        TestPoolKeys.spendBudget(dataSource, key());
        key();

        assertEquals(List.of(), rows());
    }

    @Test
    void aProviderReviewsUseWithNoKeyThatCanPayIsBlocking() throws SQLException {
        reviewsUseIt();
        assertUnavailable("no key at all");

        UUID key = key();
        assertEquals(List.of(), rows());

        TestPoolKeys.markRateLimited(key, Instant.now().plusSeconds(600));
        AttentionView resting = assertUnavailable("resting");
        TestPoolKeys.markRejected(key);
        assertEquals(resting, assertUnavailable("refused"));
        pool.remove(key);
        assertUnavailable("switched off");
    }

    /** The provider's row already says that no key can pay, so the refused key has no row of its own. */
    @Test
    void theOnlyKeyOfAReviewProviderRefusedIsOneRow() throws SQLException {
        reviewsUseIt();
        String label = "TEST-attention-refused-" + UUID.randomUUID();
        TestPoolKeys.markRejected(TestPoolKeys.addTo(provider, label, "TEST-key"));

        assertUnavailable("refused");
        assertEquals(List.of(), rowsAbout(label));

        key(); // now reviews go on, and only the refused key is left to say
        assertEquals(List.of(), rows());
        assertEquals(List.of("CREDENTIAL_REJECTED"), rowsAbout(label));
    }

    /** Raising the budget brings a key back and leaves the refused one refused: two causes, two rows. */
    @Test
    void aRefusedKeyBesideASpentBudgetKeepsItsRow() {
        String label = "TEST-attention-refused-" + UUID.randomUUID();
        TestPoolKeys.markRejected(TestPoolKeys.addTo(provider, label, "TEST-key"));
        TestPoolKeys.spendBudget(dataSource, key());

        assertEquals("KEY_BUDGET_REACHED", onlyRow().code());
        assertEquals(List.of("CREDENTIAL_REJECTED"), rowsAbout(label));
    }

    /** One press of Check ends it, so it is not "no key can pay", also for a provider of reviews. */
    @Test
    void aProviderWhoseAddressChangedSaysWhatToPress() throws SQLException {
        reviewsUseIt();
        key();
        String refused = "TEST-attention-refused-" + UUID.randomUUID();
        TestPoolKeys.markRejected(TestPoolKeys.addTo(provider, refused, "TEST-key"));
        assertEquals(List.of(), rows(), "one key can pay");

        TestPoolKeys.moveTo(provider, "https://TEST-moved.example.test/v1");

        AttentionView row = onlyRow();
        assertEquals("KEY_ADDRESS_CHANGED", row.code());
        assertEquals(Severity.WARNING, row.severity());
        assertEquals("/settings/ai-providers", row.action());
        assertEquals("No API key of LLM provider '" + name + "' can be used now: the address of its provider changed, and"
                + " a key is not sent to a new address before you check it. Press Check on the key in Settings → AI"
                + " providers. Reviews and runs on these keys are refused.", row.message());
        assertEquals(List.of("CREDENTIAL_REJECTED"), rowsAbout(refused), "two causes, two rows");
    }

    /** A provider kept for later blocks nobody, so it is no reason to ring. */
    @Test
    void aProviderNoReviewUsesRaisesNothingForAnotherReason() {
        TestPoolKeys.markRejected(key());

        assertEquals(List.of(), rows());
    }

    @Test
    void theDefaultProviderCountsAsUsed() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                run(c, "UPDATE llm_provider SET is_default = FALSE WHERE is_default");
                run(c, "UPDATE llm_provider SET is_default = TRUE WHERE id = ?", provider);
                List<AttentionView> rows = new ArrayList<>();
                ProviderKeyAttentionRows.collect(c, rows);
                assertTrue(rows.stream().anyMatch(row -> name.equals(row.subject())
                        && "PROVIDER_KEYS_UNAVAILABLE".equals(row.code())), rows.toString());
            } finally {
                c.rollback(); // the default provider belongs to other suites
                c.setAutoCommit(true);
            }
        }
    }

    /** Its own row says that it is off. */
    @Test
    void aSwitchedOffProviderHasNoRowHere() throws SQLException {
        reviewsUseIt();
        TestPoolKeys.spendBudget(dataSource, key());
        execute("UPDATE llm_provider SET enabled = FALSE WHERE id = ?", provider);

        assertEquals(List.of(), rows());
    }

    private AttentionView assertUnavailable(String why) {
        AttentionView row = onlyRow();
        assertEquals("PROVIDER_KEYS_UNAVAILABLE", row.code(), why);
        assertEquals(Severity.BLOCKING, row.severity(), why);
        assertEquals("/settings/ai-providers", row.action(), why);
        return row;
    }

    private AttentionView onlyRow() {
        List<AttentionView> rows = rows();
        assertEquals(1, rows.size(), rows.toString());
        return rows.getFirst();
    }

    private List<AttentionView> rows() {
        return queries.collect().stream().filter(row -> name.equals(row.subject())).toList();
    }

    private List<String> rowsAbout(String label) {
        return queries.collect().stream().filter(row -> label.equals(row.subject())).map(AttentionView::code).toList();
    }

    private UUID key() {
        return TestPoolKeys.addTo(provider, "TEST-attention-key-" + UUID.randomUUID(), "TEST-key");
    }

    private void reviewsUseIt() throws SQLException {
        execute("INSERT INTO repository (id, scm_type, forge_origin, workspace, slug, review_llm_provider_id,"
                + " review_llm_model) VALUES (?, 'github', 'https://TEST-forge.example.test', ?, 'TEST-repo', ?,"
                + " 'TEST-model')", repository, "TEST-attention-keys-" + repository, provider);
    }

    private void execute(String sql, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            run(c, sql, params);
        }
    }

    private static void run(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
