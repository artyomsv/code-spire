package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.factory.KeyAddressChangedException;
import dev.codespire.orchestrator.factory.KeyBudgets;
import dev.codespire.orchestrator.factory.PoolHealth;
import dev.codespire.orchestrator.factory.UsableKeys;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A switched-on LLM provider none of whose keys can pay now, at most one row for each. A budget is the row's reason when
 * at least one key reached its own: raising it is then one act that brings a key back. A provider whose address changed
 * is the next reason, and a check is that act. Any other reason is a row only
 * for a provider that reviews use, and then it speaks for the refused keys behind it: {@link RefusedKeyAttentionRows}
 * and {@link RunAttentionRows} add none for the same keys.
 *
 * <p>No text holds what was spent, a count or a rest's end: the bell pushes on every change of the list, and those move
 * while the condition holds. A reset date does not move inside its period.
 */
final class ProviderKeyAttentionRows {

    static final String BUDGET_CODE = "KEY_BUDGET_REACHED";

    static final String ADDRESS_CODE = "KEY_ADDRESS_CHANGED";

    static final String UNAVAILABLE_CODE = "PROVIDER_KEYS_UNAVAILABLE";

    private static final String SETTINGS = "/settings/ai-providers";

    private static final String REFUSED = " Reviews and runs on these keys are refused.";

    /** Whether {@code p} is the default provider or one an enabled repository names, as a condition. */
    static final String PAYS_REVIEWS = "(p.is_default OR EXISTS (SELECT 1 FROM repository r"
            + " WHERE r.enabled AND r.review_llm_provider_id = p.id))";

    private static final String PROVIDERS = "SELECT p.id, p.name, " + PAYS_REVIEWS + " AS pays_reviews"
            + " FROM llm_provider p WHERE p.enabled ORDER BY p.name, p.id";

    private static final String REVIEW_KEYS_OF_KIND = "SELECT EXISTS (SELECT 1 FROM harness_credential k"
            + " JOIN llm_provider p ON p.id = k.provider_id WHERE k.enabled AND k.type = ? AND "
            + UsableKeys.OF_SWITCHED_ON_PROVIDER + " AND " + UsableKeys.AT_VENDOR_HOST + " AND " + PAYS_REVIEWS + ")";

    /** @param paysReviews as {@link #PAYS_REVIEWS} */
    private record Provider(UUID id, String name, boolean paysReviews) {
    }

    private ProviderKeyAttentionRows() {
    }

    static void collect(Connection c, List<AttentionView> rows) throws SQLException {
        for (Provider provider : providers(c)) {
            PoolHealth health = PoolHealth.readProvider(c, provider.id());
            if (health.exhausted() && health.overBudget() > 0) {
                rows.add(new AttentionView(BUDGET_CODE, Severity.WARNING, provider.name(),
                        KeyBudgets.noKeyUsable(keyOf(provider), health.resetsAt()) + REFUSED, SETTINGS));
            } else if (health.exhausted() && health.waiting() > 0) {
                rows.add(new AttentionView(ADDRESS_CODE, Severity.WARNING, provider.name(),
                        KeyAddressChangedException.noKeyUsable(keyOf(provider)) + REFUSED, SETTINGS));
            } else if (provider.paysReviews() && noneCanPay(health)) {
                rows.add(new AttentionView(UNAVAILABLE_CODE, Severity.BLOCKING, provider.name(),
                        "LLM provider " + provider.name() + " has no API key that can pay now: each one is refused,"
                                + " resting or switched off, or there is none. Its reviews and replies are refused, and no"
                                + " agent run can use its keys."
                                + " Add a key, or switch on or check one, in Settings → AI providers.", SETTINGS));
            }
        }
    }

    private static String keyOf(Provider provider) {
        return "API key of LLM provider '" + provider.name() + "'";
    }

    /**
     * No key can pay, and neither a budget nor a new address is a reason: a provider that reviews use then has the
     * {@link #UNAVAILABLE_CODE} row.
     */
    static boolean noneCanPay(PoolHealth health) {
        return health.members() == 0 || (health.exhausted() && health.overBudget() == 0 && health.waiting() == 0);
    }

    /**
     * Whether reviews use a provider whose switched-on keys pay for runs of this key kind. When no key of the kind can
     * pay, and no budget or new address is a reason, that provider's own row says so. A provider with no switched-on
     * key does not count: its row is about another cause than the refused keys of the kind.
     */
    static boolean reviewsUseKeysOf(Connection c, String kind) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(REVIEW_KEYS_OF_KIND)) {
            ps.setString(1, kind);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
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
