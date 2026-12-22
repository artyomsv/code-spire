package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import dev.codespire.orchestrator.factory.KeyBudgets.KeyBudget;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The API keys of one LLM provider: list, add, change and record a check. {@link HarnessCredentialPool} chooses among
 * the same rows and switches them on and off.
 *
 * <p>Every write locks the provider first and the key second. Deleting a provider takes the same order, so an add that
 * waited for the delete finds no provider instead of breaking a foreign key.
 */
@ApplicationScoped
public class ProviderKeys {

    /** Neither a seat nor an erased row is a key of a provider. */
    private static final String LIVE_KEY = "k.provider_id = ? AND k.auth_mode = 'API_KEY' AND k.erased_at IS NULL";

    private static final String VIEW = "SELECT k.id, k.provider_id, k.label, k.enabled, k.rejected_at,"
            + " k.rate_limited_until, k.last_used_at, k.key_changed_at, " + KeyBudgets.COLUMNS
            + " FROM harness_credential k " + KeyBudgets.SPENT + " WHERE " + LIVE_KEY;

    private static final String UNIQUE_VIOLATION = "23505";

    private static final int DEFAULT_RESET_DAY = 1;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** A rejected key is a row on the attention panel, so a write that can change one pushes the panel again. */
    @Inject
    AttentionBroadcaster attention;

    /**
     * What an operator sends. {@code apiKey} is write-only: a blank one keeps the stored secret. No budget means no
     * limit, and no reset day means the first of the month.
     */
    public record KeyInput(String label, String apiKey, Long budgetMillicents, Integer budgetResetDay) {

        boolean hasSecret() {
            return apiKey != null && !apiKey.isBlank();
        }

        int resetDay() {
            return budgetResetDay == null ? DEFAULT_RESET_DAY : budgetResetDay;
        }

        @Override
        public String toString() {
            return "KeyInput[label=" + label + ", apiKey=" + (hasSecret() ? "***" : "none") + ", budgetMillicents="
                    + budgetMillicents + ", budgetResetDay=" + budgetResetDay + "]";
        }
    }

    /** A key as the API returns it. It has no field for the secret. */
    public record KeyView(UUID id, UUID providerId, String label, boolean enabled, Instant rejectedAt,
                          Instant rateLimitedUntil, Instant lastUsedAt, Instant keyChangedAt, KeyBudget budget) {
    }

    /** The secret a check reads, still encrypted. The outcome is recorded only while the row holds this ciphertext. */
    public record StoredKey(UUID id, String label, String ciphertext) {

        @Override
        public String toString() {
            return "StoredKey[" + id + "]";
        }
    }

    public List<KeyView> list(UUID providerId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(VIEW + " ORDER BY k.label, k.id")) {
            ps.setObject(1, providerId);
            try (ResultSet rs = ps.executeQuery()) {
                List<KeyView> keys = new ArrayList<>();
                while (rs.next()) {
                    keys.add(view(rs));
                }
                return keys;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The keys of LLM provider " + providerId + " could not be listed", e);
        }
    }

    public Optional<KeyView> get(UUID providerId, UUID keyId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(VIEW + " AND k.id = ?")) {
            ps.setObject(1, providerId);
            ps.setObject(2, keyId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(view(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The key " + keyId + " could not be read", e);
        }
    }

    /** The provider a live API key belongs to; empty for a seat, an erased key and an unknown id. */
    public Optional<UUID> providerOf(UUID keyId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT k.provider_id FROM harness_credential k"
                        + " WHERE k.id = ? AND k.auth_mode = 'API_KEY' AND k.erased_at IS NULL")) {
            ps.setObject(1, keyId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getObject(1, UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The provider of key " + keyId + " could not be read", e);
        }
    }

    /** The key's encrypted secret, for a check; empty when this provider has no such key. */
    public Optional<StoredKey> stored(UUID providerId, UUID keyId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.label, k.api_key FROM harness_credential k WHERE " + LIVE_KEY + " AND k.id = ?")) {
            ps.setObject(1, providerId);
            ps.setObject(2, keyId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new StoredKey(keyId, rs.getString("label"), rs.getString("api_key")))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The key " + keyId + " could not be read", e);
        }
    }

    /** The secret in the clear; empty when it cannot be decrypted, as after a lost keyset. */
    public Optional<String> secretOf(StoredKey stored) {
        try {
            return Optional.of(encryption.decryptString(stored.ciphertext(), HarnessCredentialPool.aad(stored.id())));
        } catch (RuntimeException undecryptable) {
            return Optional.empty();
        }
    }

    /**
     * Add a switched-on key. The caller has checked the values and asked the vendor about the secret.
     *
     * @return the new key, or empty when the provider does not exist, also when it was deleted a moment ago
     * @throws HarnessCredentialPool.DuplicateLabelException when a live key has this label
     */
    @Transactional
    public Optional<KeyView> add(UUID providerId, KeyInput in) {
        UUID id = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            if (!lockProvider(c, providerId)) {
                return Optional.empty();
            }
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO harness_credential (id, label, type, base_url, api_key, provider_id,
                                                    budget_millicents, budget_reset_day)
                    SELECT CAST(? AS uuid), CAST(? AS text), p.type, p.base_url, CAST(? AS text), p.id,
                           CAST(? AS bigint), CAST(? AS int)
                      FROM llm_provider p WHERE p.id = ?
                    """)) {
                ps.setObject(1, id);
                ps.setString(2, in.label());
                ps.setString(3, encryption.encryptString(in.apiKey(), HarnessCredentialPool.aad(id)));
                ps.setObject(4, in.budgetMillicents());
                ps.setInt(5, in.resetDay());
                ps.setObject(6, providerId);
                ps.executeUpdate();
            }
            dropHeldKey(c, providerId);
        } catch (SQLException e) {
            throw refused(in.label(), e);
        }
        attention.refresh();
        return get(providerId, id);
    }

    /**
     * Change a key in place, so its name, spending and history stay. A new secret also clears what the old one earned:
     * the refusal, the rest, and the place at the end of the rotation.
     *
     * @return the key, or empty when this provider has no such key
     * @throws HarnessCredentialPool.DuplicateLabelException when another live key has this label
     */
    @Transactional
    public Optional<KeyView> update(UUID providerId, UUID keyId, KeyInput in) {
        try (Connection c = dataSource.getConnection()) {
            if (!lockProvider(c, providerId)) {
                return Optional.empty();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE harness_credential k SET label = ?,"
                    + " budget_millicents = CAST(? AS bigint), budget_reset_day = ?, updated_at = now() WHERE "
                    + LIVE_KEY + " AND k.id = ?")) {
                ps.setString(1, in.label());
                ps.setObject(2, in.budgetMillicents());
                ps.setInt(3, in.resetDay());
                ps.setObject(4, providerId);
                ps.setObject(5, keyId);
                if (ps.executeUpdate() == 0) {
                    return Optional.empty();
                }
            }
            if (in.hasSecret()) {
                replaceSecret(c, keyId, in.apiKey());
                dropHeldKey(c, providerId);
            }
        } catch (SQLException e) {
            throw refused(in.label(), e);
        }
        attention.refresh();
        return get(providerId, keyId);
    }

    /** {@code key_changed_at} tells a later refusal of a run that started on the old secret from one of this secret. */
    private void replaceSecret(Connection c, UUID keyId, String secret) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential
                   SET api_key = ?, key_changed_at = now(), rejected_at = NULL, rate_limited_until = NULL,
                       exhausted_at = NULL, updated_at = now()
                 WHERE id = ?
                """)) {
            ps.setString(1, encryption.encryptString(secret, HarnessCredentialPool.aad(keyId)));
            ps.setObject(2, keyId);
            ps.executeUpdate();
        }
    }

    /**
     * The vendor refused this secret, so the key leaves the pool.
     *
     * @return whether the key was marked now; false when it was refused already or holds another secret by now
     */
    public boolean recordRefused(StoredKey checked) {
        return record(VendorAnswer.REFUSED, checked);
    }

    /**
     * The vendor accepted this secret, so an earlier refusal or rest is over. {@code key_changed_at} stays: the secret
     * is the same, and a refusal of a run that is still under way is about it.
     */
    public boolean recordAccepted(StoredKey checked) {
        return record(VendorAnswer.ACCEPTED, checked);
    }

    /** What the vendor said about a secret, with the statement that records it. Each binds the id and the ciphertext. */
    private enum VendorAnswer {

        REFUSED("""
                UPDATE harness_credential
                   SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(), updated_at = now()
                 WHERE id = ? AND api_key = ? AND rejected_at IS NULL
                """),

        ACCEPTED("""
                UPDATE harness_credential SET rejected_at = NULL, rate_limited_until = NULL, updated_at = now()
                 WHERE id = ? AND api_key = ? AND (rejected_at IS NOT NULL OR rate_limited_until IS NOT NULL)
                """);

        private final String sql;

        VendorAnswer(String sql) {
            this.sql = sql;
        }
    }

    private boolean record(VendorAnswer answer, StoredKey checked) {
        boolean changed;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(answer.sql)) {
            ps.setObject(1, checked.id());
            ps.setString(2, checked.ciphertext());
            changed = ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("The check of key " + checked.id() + " could not be recorded", e);
        }
        if (changed) {
            attention.refresh();
        }
        return changed;
    }

    /**
     * Adds a secret as a switched-on key named after its provider, on the caller's connection: the first key of a new
     * provider, and the key a provider held in its own row. A switched-off provider's key is switched on too, because
     * the provider's own state blocks it, and switching the provider on is then all it takes.
     *
     * <p>The live-label index decides which names are taken, so the loop asks it by inserting. A provider's name may
     * be longer than a label, and is cut to leave room for the number. The provider must exist and be locked, or
     * inserted, by the caller's transaction: with no provider no name is ever free.
     *
     * @return the label the key got
     */
    public String addNamedAfterProvider(Connection c, UUID providerId, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_credential (id, label, type, base_url, api_key, provider_id)
                SELECT CAST(? AS uuid), left(p.name, 128 - char_length(s.suffix)) || s.suffix, p.type, p.base_url,
                       CAST(? AS text), p.id
                  FROM llm_provider p CROSS JOIN (SELECT CAST(? AS text) AS suffix) s
                 WHERE p.id = ?
                ON CONFLICT (label) WHERE erased_at IS NULL DO NOTHING
                RETURNING label
                """)) {
            ps.setObject(1, id);
            ps.setString(2, encryption.encryptString(secret, HarnessCredentialPool.aad(id)));
            ps.setString(3, "");
            ps.setObject(4, providerId);
            for (int number = 2; ; number++) {
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getString("label");
                    }
                }
                ps.setString(3, " (" + number + ")");
            }
        }
    }

    /**
     * Empties the place where a provider held its own key. After {@link ProviderKeyMove} only a key it could not
     * decrypt is left there, and it is reported at every start until the operator enters a secret again.
     */
    static void dropHeldKey(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE llm_provider SET api_key = NULL, updated_at = now() WHERE id = ? AND api_key IS NOT NULL")) {
            ps.setObject(1, providerId);
            ps.executeUpdate();
        }
    }

    /** The lock an UPDATE of the provider takes: a delete waits for it, and a repository save that names it does not. */
    private static boolean lockProvider(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM llm_provider WHERE id = ? FOR NO KEY UPDATE")) {
            ps.setObject(1, providerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static IllegalStateException refused(String label, SQLException e) {
        return UNIQUE_VIOLATION.equals(e.getSQLState())
                ? new HarnessCredentialPool.DuplicateLabelException(label, e)
                : new IllegalStateException("The key could not be stored", e);
    }

    private static KeyView view(ResultSet rs) throws SQLException {
        return new KeyView(rs.getObject("id", UUID.class), rs.getObject("provider_id", UUID.class),
                rs.getString("label"), rs.getBoolean("enabled"), HarnessCredentialPool.instant(rs, "rejected_at"),
                HarnessCredentialPool.instant(rs, "rate_limited_until"),
                HarnessCredentialPool.instant(rs, "last_used_at"),
                HarnessCredentialPool.instant(rs, "key_changed_at"), KeyBudgets.read(rs));
    }
}
