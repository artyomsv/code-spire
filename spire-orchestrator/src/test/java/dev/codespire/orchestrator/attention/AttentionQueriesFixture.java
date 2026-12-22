package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.UUID;

/** A deployment with nothing configured, and the rows that configure it, for the tests of {@link AttentionQueries}. */
abstract class AttentionQueriesFixture {

    @Inject
    AttentionQueries queries;

    @Inject
    DataSource dataSource;

    Set<String> codes() {
        return queries.collect().stream().map(AttentionView::code).collect(java.util.stream.Collectors.toSet());
    }

    void sql(String statement) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(statement);
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }

    /**
     * The default review model every fixture here chooses, deliberately NOT the repo-wide
     * {@code TEST-MODEL}. Whether the default provider's model is priceable now decides a row, and
     * priceability lives in {@code llm_model} — a table other suites also write. Sharing a name would
     * make this class's outcome depend on which suite ran first.
     */
    static final String MODEL = "TEST-ATTENTION-MODEL";

    @BeforeEach
    void reset() {
        TestPoolKeys.eraseAll(dataSource);
        sql("DELETE FROM llm_provider");
        sql("DELETE FROM app_setting WHERE key = 'llm.default-model'");
        // Providers before the catalog they reference, matching the in-use guard's own direction.
        // Reset rather than tolerated: an uncatalogued model is unpriceable BY DESIGN, so a stray
        // catalog row left by an earlier suite would silently decide MODEL_NOT_PRICEABLE here.
        sql("DELETE FROM llm_model_rate");
        sql("DELETE FROM llm_model");
        sql("DELETE FROM provider_author");
        sql("DELETE FROM repository_account");
        sql("DELETE FROM scm_provider");
        sql("DELETE FROM context_provider");
        sql("DELETE FROM dlq_entry");
        sql("DELETE FROM review_event");
        sql("DELETE FROM review_status");
    }

    /** Writes the row; a default provider gets {@link #MODEL} as the default review model. */
    void insertLlmProvider(TestLlmProvider provider) {
        provider.statements(MODEL).forEach(this::sql);
    }

    void insertScmProvider(String name, String botAccountId, String botUsername) {
        sql("INSERT INTO scm_provider (id, name, type, base_url, auth_kind, auth_secret, "
                + "bot_account_id, bot_username, enabled) VALUES ('" + UUID.randomUUID() + "', '" + name
                + "', 'stub', 'https://scm.example.invalid', 'bearer', 'TEST-SECRET', '"
                + botAccountId + "', " + (botUsername == null ? "NULL" : "'" + botUsername + "'") + ", TRUE)");
    }
}
