package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.llm.LlmProviderRows;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Moves the key each {@code llm_provider} row still holds into {@code harness_credential}, the one table of vendor
 * keys, and empties the column. V157 cannot do it: a ciphertext is bound to its row id, so a moved secret must be
 * decrypted and encrypted again.
 *
 * <p>A secret that cannot be decrypted stays where it is and is named in the log at every start. It stops neither the
 * other providers nor the service: one bad row must not stop every review.
 */
@ApplicationScoped
public class ProviderKeyMove {

    private static final Logger LOG = Logger.getLogger(ProviderKeyMove.class);

    /**
     * Before anything that can ask for a key: the scheduler starts at {@code PLATFORM_BEFORE} and the messaging
     * channels at {@code LIBRARY_BEFORE}, and CDI notifies a lower value first. Flyway has run before any observer.
     */
    static final int PRIORITY = Interceptor.Priority.PLATFORM_BEFORE - 10;

    /** Any constant shared by every orchestrator; it names this one piece of startup work. */
    static final long MOVE_LOCK = 0x4B45_594D_4F56_45L;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** A provider that still holds its own key. {@code toString} leaves the ciphertext out. */
    private record HeldKey(UUID providerId, String providerName, String ciphertext) {
        @Override
        public String toString() {
            return "HeldKey[" + providerId + "]";
        }
    }

    void onStart(@Observes @Priority(PRIORITY) StartupEvent started) {
        moveAll();
    }

    /**
     * One transaction, so a key is never in both places or in neither. The advisory lock is taken before the rows are
     * read: a second orchestrator then reads after the first commits and finds nothing left to move.
     *
     * @return how many providers no longer hold a key of their own
     */
    public int moveAll() {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int moved = moveAll(c);
                c.commit();
                if (moved > 0) {
                    LOG.infof("Moved the key of %d LLM provider(s) into the key pool", moved);
                }
                return moved;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The keys of the LLM providers could not be moved", e);
        }
    }

    private int moveAll(Connection c) throws SQLException {
        try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            lock.setLong(1, MOVE_LOCK);
            lock.execute();
        }
        int moved = 0;
        for (HeldKey held : heldKeys(c)) {
            Optional<String> secret = secretOf(held);
            if (secret.isEmpty()) {
                continue;
            }
            if (!poolSecrets(c, held.providerId()).contains(secret.orElseThrow())) {
                addToPool(c, held.providerId(), secret.orElseThrow());
            }
            emptyColumn(c, held.providerId());
            moved++;
        }
        return moved;
    }

    /** Locked, so an operator's save of the same provider waits instead of writing a key this would then erase. */
    private static List<HeldKey> heldKeys(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, name, api_key FROM llm_provider
                 WHERE api_key IS NOT NULL ORDER BY created_at, id FOR UPDATE
                """); ResultSet rs = ps.executeQuery()) {
            List<HeldKey> held = new ArrayList<>();
            while (rs.next()) {
                held.add(new HeldKey(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("api_key")));
            }
            return held;
        }
    }

    private Optional<String> secretOf(HeldKey held) {
        try {
            return Optional.of(encryption.decryptString(held.ciphertext(), LlmProviderRows.aad(held.providerId())));
        } catch (RuntimeException undecryptable) {
            // The exception is not logged: a decoder's message can quote the stored value.
            LOG.errorf("The key of LLM provider \"%s\" could not be decrypted, so it was not moved and the provider"
                    + " has no usable key; add its key again", held.providerName());
            return Optional.empty();
        }
    }

    /** The secrets this provider's live keys hold, switched-off keys included: the same secret is never stored twice. */
    private List<String> poolSecrets(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, api_key FROM harness_credential
                 WHERE provider_id = ? AND auth_mode = 'API_KEY' AND erased_at IS NULL
                """)) {
            ps.setObject(1, providerId);
            try (ResultSet rs = ps.executeQuery()) {
                List<String> secrets = new ArrayList<>();
                while (rs.next()) {
                    UUID id = rs.getObject("id", UUID.class);
                    try {
                        secrets.add(encryption.decryptString(rs.getString("api_key"), HarnessCredentialPool.aad(id)));
                    } catch (RuntimeException undecryptable) {
                        // Unreadable, so it cannot be the same usable key. Dispatch retires it when it is picked.
                        LOG.warnf("harness credential %s could not be decrypted to compare it with its provider's key",
                                id);
                    }
                }
                return secrets;
            }
        }
    }

    /**
     * Adds the secret as a switched-on key named after its provider, also when the provider is switched off: the
     * provider's own state blocks the key then, and switching the provider on brings it back as before.
     *
     * <p>The live-label index decides which names are taken, so the loop asks it by inserting. A provider's name may
     * be longer than a label, and is cut to leave room for the number.
     */
    private void addToPool(Connection c, UUID providerId, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_credential (id, label, type, base_url, api_key, provider_id)
                SELECT CAST(? AS uuid), left(p.name, 128 - char_length(s.suffix)) || s.suffix, p.type, p.base_url,
                       CAST(? AS text), p.id
                  FROM llm_provider p CROSS JOIN (SELECT CAST(? AS text) AS suffix) s
                 WHERE p.id = ?
                ON CONFLICT (label) WHERE erased_at IS NULL DO NOTHING
                """)) {
            ps.setObject(1, id);
            ps.setString(2, encryption.encryptString(secret, HarnessCredentialPool.aad(id)));
            ps.setString(3, "");
            ps.setObject(4, providerId);
            for (int number = 2; ps.executeUpdate() == 0; number++) {
                ps.setString(3, " (" + number + ")");
            }
        }
    }

    private static void emptyColumn(Connection c, UUID providerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE llm_provider SET api_key = NULL, updated_at = now() WHERE id = ?")) {
            ps.setObject(1, providerId);
            ps.executeUpdate();
        }
    }
}
