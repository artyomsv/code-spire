package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.ProviderKeys.KeyInput;
import io.quarkus.arc.Arc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * API keys for suites that need one, added as the API adds them, and the way to clear them: the schema keeps a provider
 * while a live key names it.
 */
public final class TestPoolKeys {

    private static final String SPENDING = "TEST-pool-key-spending";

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
        return bean(ProviderKeys.class).add(at(provider), new KeyInput(label, secret, null, null)).orElseThrow().id();
    }

    /** The provider with the address it has now, as the API passes it after the vendor accepted a secret there. */
    public static ProviderKeys.TestedAt at(UUID provider) {
        try (Connection c = bean(DataSource.class).getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT base_url FROM llm_provider WHERE id = ?")) {
            ps.setObject(1, provider);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new ProviderKeys.TestedAt(provider, rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the TEST provider " + provider, e);
        }
    }

    /** Gives a provider another address, as an operator's save of it does. */
    public static void moveTo(UUID provider, String baseUrl) {
        execute(bean(DataSource.class), "UPDATE llm_provider SET base_url = ? WHERE id = ?", baseUrl, provider);
    }

    /** Puts a key or a seat in the state a vendor's refusal leaves. How a refusal gets there has its own tests. */
    public static void markRejected(UUID member) {
        mark("UPDATE harness_credential SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(),"
                + " updated_at = now() WHERE id = ? AND rejected_at IS NULL", member);
    }

    /** Puts a key or a seat at rest until exactly this time, also when it rested longer. */
    public static void markRateLimited(UUID member, Instant until) {
        mark("UPDATE harness_credential SET rate_limited_until = ?, exhausted_at = now(), updated_at = now()"
                + " WHERE id = ? AND rejected_at IS NULL", Timestamp.from(until), member);
    }

    /** A state that was not set would let a test pass for another reason. */
    private static void mark(String sql, Object... params) {
        if (execute(bean(DataSource.class), sql, params) != 1) {
            throw new IllegalStateException("setup failed: no such member, or it is refused already: " + sql);
        }
    }

    /** For a suite that needs a provider another suite may have left with no key. */
    public static void ensureUsable(UUID provider) {
        if (!(bean(HarnessCredentialPool.class).selectForProvider(provider)
                instanceof HarnessCredentialPool.Selection.Chosen)) {
            addTo(provider, "TEST-usable-" + UUID.randomUUID(), "TEST-key");
        }
    }

    /** Puts a key exactly at its budget: a limit of 1 millicent, spent now. {@link #forgetSpending} takes it back. */
    public static void spendBudget(DataSource dataSource, UUID key) {
        execute(dataSource, "UPDATE harness_credential SET budget_millicents = 1 WHERE id = ?", key);
        execute(dataSource, "INSERT INTO llm_charge (id, subject_id, call_ref, kind, model, pricing_mode, token_type,"
                + " tokens, rate_millicents_per_million, cost_millicents, credential_ref)"
                + " VALUES (gen_random_uuid(), ?, ?, 'REVIEW', 'TEST-model', 'METERED', 'INPUT', 1, 1, 1, ?)",
                SPENDING, SPENDING + "|" + UUID.randomUUID(), key.toString());
    }

    /** The ledger is shared by every suite, and caps and costs are summed over it. */
    public static void forgetSpending(DataSource dataSource) {
        execute(dataSource, "DELETE FROM llm_charge WHERE subject_id = ?", SPENDING);
    }

    /** When the budget of a key starts again, as the API shows it. */
    public static Instant resetOf(UUID provider, UUID key) {
        return bean(ProviderKeys.class).get(provider, key).orElseThrow().budget().resetsAt();
    }

    private static int execute(DataSource dataSource, String sql, Object... params) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + sql, e);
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
