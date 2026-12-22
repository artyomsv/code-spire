package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * What a check of an API key needs, and what its answer changes: the stored secret with the address it is sent to, and
 * the vendor's refusal or acceptance of it. {@link ProviderKeys} adds and changes the keys.
 */
@ApplicationScoped
public class ProviderKeyChecks {

    /** A live key with its provider's address, from one row version of each: a secret is never paired with another URL. */
    private static final String STORED = "SELECT k.id, k.label, k.api_key, p.id AS provider_id, p.name, p.type, p.base_url"
            + " FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id"
            + " WHERE k.id = ? AND k.auth_mode = 'API_KEY' AND k.erased_at IS NULL"
            + " AND (CAST(? AS uuid) IS NULL OR k.provider_id = CAST(? AS uuid))";

    /** The row still holds what was checked. Binds the id, the ciphertext and the address. */
    private static final String AS_CHECKED = " WHERE id = ? AND api_key = ?"
            + " AND (SELECT p.base_url FROM llm_provider p WHERE p.id = provider_id) = ? AND ";

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** A rejected key is a row on the attention panel, so an answer that changes one pushes the panel again. */
    @Inject
    AttentionBroadcaster attention;

    /** What the vendor said about a secret, with the statement that records it. */
    private enum VendorAnswer {

        REFUSED("UPDATE harness_credential SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(),"
                + " updated_at = now()" + AS_CHECKED + "rejected_at IS NULL"),

        ACCEPTED("UPDATE harness_credential SET rejected_at = NULL, rate_limited_until = NULL, updated_at = now()"
                + AS_CHECKED + "(rejected_at IS NOT NULL OR rate_limited_until IS NOT NULL)");

        private final String sql;

        VendorAnswer(String sql) {
            this.sql = sql;
        }
    }

    /**
     * What a check needs: the secret, still encrypted, and the provider it is sent to. The outcome is recorded only
     * while the key holds this ciphertext and its provider has this address.
     */
    public record StoredKey(UUID id, String label, String ciphertext, KeyProvider provider) {

        @Override
        public String toString() {
            return "StoredKey[" + id + "]";
        }
    }

    /** The provider of a {@link StoredKey}: which vendor's API it speaks, and where. */
    public record KeyProvider(UUID id, String name, String type, String baseUrl) {
    }

    /** A live API key of any provider, for a check; empty for a seat, an erased key and an unknown id. */
    public Optional<StoredKey> stored(UUID keyId) {
        return stored(null, keyId);
    }

    /** The same, only when it is this provider's; null is any provider. */
    public Optional<StoredKey> stored(UUID providerId, UUID keyId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(STORED)) {
            ps.setObject(1, keyId);
            ps.setObject(2, providerId);
            ps.setObject(3, providerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                KeyProvider provider = new KeyProvider(rs.getObject("provider_id", UUID.class), rs.getString("name"),
                        rs.getString("type"), rs.getString("base_url"));
                return Optional.of(new StoredKey(keyId, rs.getString("label"), rs.getString("api_key"), provider));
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
     * The vendor refused this secret, so the key leaves the pool.
     *
     * @return whether the key was marked now; false when it was refused already, or when it holds another secret or its
     *         provider has another address by now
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

    private boolean record(VendorAnswer answer, StoredKey checked) {
        boolean changed;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(answer.sql)) {
            ps.setObject(1, checked.id());
            ps.setString(2, checked.ciphertext());
            ps.setString(3, checked.provider().baseUrl());
            changed = ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("The check of key " + checked.id() + " could not be recorded", e);
        }
        if (changed) {
            attention.refresh();
        }
        return changed;
    }
}
