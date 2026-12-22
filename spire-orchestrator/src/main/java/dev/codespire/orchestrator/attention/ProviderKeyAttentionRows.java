package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.factory.KeyBudgets;
import dev.codespire.orchestrator.factory.PoolHealth;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A switched-on LLM provider none of whose keys can pay now, at most one row for each. A budget is the row's reason when
 * at least one key reached its own: raising it is then one act that brings a key back. Any other reason is a row only
 * for a provider that reviews use.
 *
 * <p>No text holds what was spent, a count or a rest's end: the bell pushes on every change of the list, and those move
 * while the condition holds. A reset date does not move inside its period.
 */
final class ProviderKeyAttentionRows {

    static final String BUDGET_CODE = "KEY_BUDGET_REACHED";

    static final String UNAVAILABLE_CODE = "PROVIDER_KEYS_UNAVAILABLE";

    private static final String SETTINGS = "/settings/ai-providers";

    private static final String PROVIDERS = """
            SELECT p.id, p.name,
                   p.is_default OR EXISTS (SELECT 1 FROM repository r
                                            WHERE r.enabled AND r.review_llm_provider_id = p.id) AS pays_reviews
              FROM llm_provider p
             WHERE p.enabled
             ORDER BY p.name, p.id
            """;

    /** @param paysReviews whether it is the default provider or one an enabled repository names */
    private record Provider(UUID id, String name, boolean paysReviews) {
    }

    private ProviderKeyAttentionRows() {
    }

    static void collect(Connection c, List<AttentionView> rows) throws SQLException {
        for (Provider provider : providers(c)) {
            PoolHealth health = PoolHealth.readProvider(c, provider.id());
            if (health.exhausted() && health.overBudget() > 0) {
                rows.add(new AttentionView(BUDGET_CODE, Severity.WARNING, provider.name(),
                        "No API key of LLM provider " + provider.name() + " can pay now, and at least one has reached"
                                + " its budget. " + KeyBudgets.startsAgain(health.resetsAt()), SETTINGS));
            } else if (provider.paysReviews() && (health.members() == 0 || health.exhausted())) {
                rows.add(new AttentionView(UNAVAILABLE_CODE, Severity.BLOCKING, provider.name(),
                        "LLM provider " + provider.name() + " has no API key that can pay now: each one is refused,"
                                + " resting or switched off, or there is none. Its reviews and replies are refused."
                                + " Add a key, or switch on or check one, in Settings → AI providers.", SETTINGS));
            }
        }
    }

    private static List<Provider> providers(Connection c) throws SQLException {
        List<Provider> providers = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(PROVIDERS); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                providers.add(new Provider(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getBoolean("pays_reviews")));
            }
        }
        return providers;
    }
}
