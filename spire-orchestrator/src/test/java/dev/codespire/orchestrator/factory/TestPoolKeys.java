package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.ProviderKeys.KeyInput;
import io.quarkus.arc.Arc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * API keys for suites that need one, added as the API adds them, and the way to clear them: the schema keeps a provider
 * while a live key names it.
 */
public final class TestPoolKeys {

    private TestPoolKeys() {
    }

    /**
     * A key at the vendor's own API, so a harness run may use it. It belongs to a provider of these suites alone: a key
     * on another suite's provider would keep that suite from deleting it.
     */
    public static UUID add(String label, String type, String secret) {
        return addTo(providerAtTheVendor(type), label, secret);
    }

    public static UUID addTo(UUID provider, String label, String secret) {
        return bean(ProviderKeys.class).add(provider, new KeyInput(label, secret, null, null)).orElseThrow().id();
    }

    /** For a suite that needs a provider another suite may have left with no key. */
    public static void ensureUsable(UUID provider) {
        if (!(bean(HarnessCredentialPool.class).selectForProvider(provider)
                instanceof HarnessCredentialPool.Selection.Chosen)) {
            addTo(provider, "TEST-usable-" + UUID.randomUUID(), "TEST-key");
        }
    }

    /** Erases every API key, as the pool does for a used one: another suite's runs still point at the rows. */
    public static void eraseAll(DataSource dataSource) {
        erase(dataSource, null);
    }

    /** The same for the keys of one provider, so its suite can delete it. */
    public static void eraseOf(DataSource dataSource, UUID provider) {
        erase(dataSource, provider);
    }

    private static void erase(DataSource dataSource, UUID provider) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential SET api_key = NULL, account_ref = NULL, enabled = FALSE, erased_at = now()
                 WHERE auth_mode = 'API_KEY' AND erased_at IS NULL
                   AND (CAST(? AS uuid) IS NULL OR provider_id = CAST(? AS uuid))
                """)) {
            ps.setObject(1, provider);
            ps.setObject(2, provider);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("could not erase the API keys", e);
        }
    }

    private static UUID providerAtTheVendor(String type) {
        String name = "TEST-pool-provider-" + type;
        try (Connection c = bean(DataSource.class).getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)
                    SELECT gen_random_uuid(), CAST(? AS text), CAST(? AS text), provider_base_url(CAST(? AS text), ''),
                           TRUE, FALSE
                     WHERE NOT EXISTS (SELECT 1 FROM llm_provider WHERE name = CAST(? AS text))
                    """)) {
                ps.setString(1, name);
                ps.setString(2, type);
                ps.setString(3, type);
                ps.setString(4, name);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM llm_provider WHERE name = ?")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getObject(1, UUID.class);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not find or make the TEST provider of " + type, e);
        }
    }

    private static <T> T bean(Class<T> type) {
        return Arc.container().instance(type).get();
    }
}
