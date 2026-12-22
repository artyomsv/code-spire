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

    /**
     * The {@code app_setting} that says the keys were compared with each other. Two build keys that V157 linked to two
     * providers can be copies although no provider held a key, so the first start compares all of them, and only it.
     */
    static final String COMPARED = "provider-keys.copies-compared";

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ProviderKeys keys;

    /**
     * A provider that still holds its own key. {@code toString} leaves the ciphertext out.
     *
     * @param refused whether the vendor refused the key at the provider's last check
     */
    private record HeldKey(UUID providerId, String providerName, String type, String ciphertext, boolean refused) {
        @Override
        public String toString() {
            return "HeldKey[" + providerId + "]";
        }
    }

    /** A held key that could be decrypted. {@code toString} leaves the secret out. */
    private record ReadableKey(HeldKey held, String secret) {
        @Override
        public String toString() {
            return "ReadableKey[" + held.providerId() + "]";
        }
    }

    /** A live key of the pool, decrypted to compare it. {@code toString} leaves the secret out. */
    private record PoolKey(UUID providerId, String providerName, String type, String label, boolean blocked,
                           String secret) {

        /** The same secret at the same vendor, under another provider: one account that two budgets count apart. */
        boolean isCopyOf(PoolKey other) {
            return !providerId.equals(other.providerId()) && type.equals(other.type()) && secret.equals(other.secret());
        }

        @Override
        public String toString() {
            return "PoolKey[" + label + "]";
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
        List<ReadableKey> toMove = readable(heldKeys(c));
        boolean firstStart = !compared(c);
        if (toMove.isEmpty() && !firstStart) {
            return 0; // the pool is not decrypted at every start, also while a held key stays unreadable
        }
        List<PoolKey> pool = poolKeys(c);
        List<PoolKey> moved = new ArrayList<>();
        for (ReadableKey key : toMove) {
            moved.add(move(c, key, pool));
        }
        warnAboutCopies(pool, firstStart ? pool : moved);
        if (firstStart) {
            rememberCompared(c);
        }
        return moved.size();
    }

    /** Those that cannot be read stay where they are. */
    private List<ReadableKey> readable(List<HeldKey> heldKeys) {
        List<ReadableKey> readable = new ArrayList<>();
        for (HeldKey held : heldKeys) {
            secretOf(held).ifPresent(secret -> readable.add(new ReadableKey(held, secret)));
        }
        return readable;
    }

    /** @return the key of the pool that has this secret for the provider now: the one it had, or a new one */
    private PoolKey move(Connection c, ReadableKey key, List<PoolKey> pool) throws SQLException {
        HeldKey held = key.held();
        PoolKey own = ownKey(pool, held, key.secret());
        if (own == null) {
            String label = keys.addNamedAfterProvider(c, held.providerId(), key.secret());
            own = new PoolKey(held.providerId(), held.providerName(), held.type(), label, false, key.secret());
            pool.add(own); // the next provider may hold the same secret
        }
        warnAboutState(held, own);
        ProviderKeys.dropHeldKey(c, held.providerId());
        return own;
    }

    private static boolean compared(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_setting WHERE key = ?")) {
            ps.setString(1, COMPARED);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void rememberCompared(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO app_setting (key, value) VALUES (?, 'true')")) {
            ps.setString(1, COMPARED);
            ps.executeUpdate();
        }
    }

    /** The key with this secret that the provider has in the pool already, or null: it is never stored twice there. */
    private static PoolKey ownKey(List<PoolKey> pool, HeldKey held, String secret) {
        return pool.stream().filter(key -> key.providerId().equals(held.providerId()) && key.secret().equals(secret))
                .findFirst().orElse(null);
    }

    /** Nothing is switched on or marked here: an operator or the vendor decides that, and the log says what to look at. */
    private static void warnAboutState(HeldKey held, PoolKey own) {
        if (own.blocked()) {
            LOG.warnf("LLM provider \"%s\" paid with a key that is switched off or refused in the key pool as"
                    + " \"%s\"; switch that key on or check it, or the provider's reviews have no key",
                    held.providerName(), own.label());
        } else if (held.refused()) {
            LOG.warnf("The vendor refused the key of LLM provider \"%s\" at its last check before the upgrade; the key"
                    + " is in use in the key pool as \"%s\", so check it or replace it", held.providerName(), own.label());
        }
    }

    /**
     * Each provider keeps its own copy of a secret, because repositories name the provider that pays. A budget then
     * counts one copy alone, and a refused or replaced key leaves the other in use, which only the operator can settle.
     * Each pair is named once, when one of the two is among {@code looked}.
     */
    private static void warnAboutCopies(List<PoolKey> pool, List<PoolKey> looked) {
        for (int i = 0; i < pool.size(); i++) {
            for (PoolKey earlier : pool.subList(0, i)) {
                PoolKey key = pool.get(i);
                if (key.isCopyOf(earlier) && (looked.contains(key) || looked.contains(earlier))) {
                    LOG.warnf("One API key is stored twice: as \"%s\" of LLM provider \"%s\" and as \"%s\" of LLM provider"
                            + " \"%s\"; a budget counts each copy alone, so split it between them, or remove one copy",
                            key.label(), key.providerName(), earlier.label(), earlier.providerName());
                }
            }
        }
    }

    /** Locked, so an operator's save of the same provider waits instead of writing a key this would then erase. */
    private static List<HeldKey> heldKeys(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, name, type, api_key, last_check_ok IS FALSE AS refused FROM llm_provider
                 WHERE api_key IS NOT NULL ORDER BY created_at, id FOR UPDATE
                """); ResultSet rs = ps.executeQuery()) {
            List<HeldKey> held = new ArrayList<>();
            while (rs.next()) {
                held.add(new HeldKey(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("type"),
                        rs.getString("api_key"), rs.getBoolean("refused")));
            }
            return held;
        }
    }

    private Optional<String> secretOf(HeldKey held) {
        try {
            return Optional.of(encryption.decryptString(held.ciphertext(), LlmProviderRows.aad(held.providerId())));
        } catch (RuntimeException undecryptable) {
            // The exception is not logged: a decoder's message can quote the stored value.
            LOG.errorf("An old key of LLM provider \"%s\" could not be decrypted, so it was not moved into the key"
                    + " pool; add a key to this provider, or replace one it has, and this message stops",
                    held.providerName());
            return Optional.empty();
        }
    }

    /**
     * Every live key, switched-off keys and keys of switched-off providers included: a copy that is off today can be
     * switched on. A usable key comes first, so a second key of one provider with the same secret that is switched off
     * raises no warning.
     */
    private List<PoolKey> poolKeys(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT k.id, k.provider_id, p.name, k.type, k.label, k.api_key,
                       NOT k.enabled OR k.rejected_at IS NOT NULL AS blocked
                  FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id
                 WHERE k.auth_mode = 'API_KEY' AND k.erased_at IS NULL ORDER BY blocked, k.label
                """); ResultSet rs = ps.executeQuery()) {
            List<PoolKey> poolKeys = new ArrayList<>();
            while (rs.next()) {
                UUID id = rs.getObject("id", UUID.class);
                try {
                    poolKeys.add(new PoolKey(rs.getObject("provider_id", UUID.class), rs.getString("name"),
                            rs.getString("type"), rs.getString("label"), rs.getBoolean("blocked"),
                            encryption.decryptString(rs.getString("api_key"), HarnessCredentialPool.aad(id))));
                } catch (RuntimeException undecryptable) {
                    // Unreadable, so it cannot be the same usable key. Dispatch retires it when it is picked.
                    LOG.warnf("harness credential %s could not be decrypted to compare it with the other keys", id);
                }
            }
            return poolKeys;
        }
    }
}
