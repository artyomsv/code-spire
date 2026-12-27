package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * A key that comes with its provider and not from the key form: the first key of a new provider, and the key a provider
 * held in its own row before the pool ({@link ProviderKeyMove}). {@link ProviderKeys} adds and changes all others.
 */
@ApplicationScoped
public class ProviderOwnKeys {

    @Inject
    EncryptionService encryption;

    /**
     * Adds a secret as a switched-on key named after its provider, on the caller's connection. A switched-off provider's
     * key is switched on too, because the provider's own state blocks it, and switching the provider on is then all it
     * takes.
     *
     * <p>The key is accepted at the address its secret was in use at: for a held key the one kept beside it, also when
     * the provider moved since, and for a new provider its own, where the caller just tested the secret.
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
                SELECT CAST(? AS uuid), left(p.name, 128 - char_length(s.suffix)) || s.suffix, p.type,
                       COALESCE(p.api_key_base_url, p.base_url), CAST(? AS text), p.id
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
    static void drop(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE llm_provider SET api_key = NULL, api_key_base_url = NULL,"
                + " updated_at = now() WHERE id = ? AND api_key IS NOT NULL")) {
            ps.setObject(1, providerId);
            ps.executeUpdate();
        }
    }
}
