package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.PoolMember;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * The one pick of an API key for {@link HarnessCredentialPool}: find the key that is next, wait for its row, ask the
 * whole rule again, and stamp the use.
 *
 * <p><b>Why the rule is asked twice.</b> The key found first may be locked by a change that is not committed yet: a
 * lower budget, a rest, a refusal, a new secret, a switch-off. After the wait the row says something else, so
 * {@link UsableKeys#USABLE} is read again in a new statement, which sees everything committed by then. A key that no
 * longer qualifies is left, and the next one is looked for.
 *
 * <p>A pick joins the caller's transaction when there is one: a work item claims its build and picks the key in one
 * transaction, and the key's row then stays locked until that claim ends. With none, the pick is its own transaction.
 */
@ApplicationScoped
public class KeyPicks {

    /** The pool's category, so a refusal reads in the log beside the pool's own. */
    private static final Logger LOG = Logger.getLogger(HarnessCredentialPool.class);

    /**
     * Which keys a pick may take: a condition with its placeholders, so no caller can hand in a text of its own. It
     * uses {@link UsableKeys}'s aliases.
     */
    enum Scope {

        /** Keys at the vendor's own API, of one vendor or, for null, of every one. Binds the vendor twice. */
        VENDOR(UsableKeys.AT_VENDOR_HOST + " AND (CAST(? AS text) IS NULL OR k.type = CAST(? AS text))"),

        /** The keys of one provider. Binds its id. */
        PROVIDER("k.provider_id = CAST(? AS uuid)"),

        /** One key, if it is this provider's. Binds the provider's id, then the key's. */
        KEY_OF_PROVIDER("k.provider_id = CAST(? AS uuid) AND k.id = CAST(? AS uuid)");

        private final String next;
        private final String take;

        Scope(String condition) {
            String rule = UsableKeys.USABLE + " AND " + condition;
            this.next = "SELECT k.id FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id WHERE " + rule
                    + " ORDER BY k.exhausted_at NULLS FIRST, k.last_used_at NULLS FIRST LIMIT 1";
            this.take = "UPDATE harness_credential k SET last_used_at = now(), updated_at = now() FROM llm_provider p"
                    + " WHERE k.id = ? AND p.id = k.provider_id AND " + rule
                    + " RETURNING k.id, k.label, k.type, p.base_url, k.api_key, k.secret_version";
        }
    }

    /** Waits for whoever changes the row. The lock an UPDATE takes, so a run that names the key does not wait. */
    private static final String LOCK = "SELECT 1 FROM harness_credential WHERE id = ? FOR NO KEY UPDATE";

    /** The key left the pool only while it holds the text that could not be read: one entered meanwhile is not it. */
    private static final String REFUSE_UNREADABLE = """
            UPDATE harness_credential
               SET rejected_at = now(), rate_limited_until = NULL, exhausted_at = now(), updated_at = now()
             WHERE id = ? AND api_key = ? AND rejected_at IS NULL
            """;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** A picked row with its secret still encrypted. {@code toString} leaves the ciphertext out. */
    private record Picked(UUID id, String label, String type, String baseUrl, String ciphertext, int secretVersion) {

        @Override
        public String toString() {
            return "Picked[" + id + "]";
        }
    }

    /**
     * Hands out the next key of {@code scope}, or none when no key qualifies. {@code params} are for its placeholders.
     *
     * <p>A key that cannot be decrypted is marked refused and the next one is picked, so it does not refuse a call that
     * another key can pay. The loop ends: each turn but the last needs a key that another session changed meanwhile, or
     * that this one just took out of the pool.
     */
    Optional<PoolMember> pick(Scope scope, Object... params) {
        while (true) {
            Optional<UUID> next = next(scope, params);
            if (next.isEmpty()) {
                return Optional.empty();
            }
            Optional<PoolMember> member = take(scope, next.orElseThrow(), params).flatMap(this::readable);
            if (member.isPresent()) {
                return member;
            }
        }
    }

    private Optional<UUID> next(Scope scope, Object... params) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(scope.next)) {
            bind(ps, 1, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getObject("id", UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw unreadablePool(e);
        }
    }

    /** Empty when the key no longer qualifies once its row is ours. */
    private Optional<Picked> take(Scope scope, UUID id, Object... params) {
        try (Connection c = dataSource.getConnection()) {
            // The data source refuses a commit on a connection that takes part in the caller's transaction.
            return QuarkusTransaction.isActive()
                    ? lockAndStamp(c, scope, id, params)
                    : takeAlone(c, scope, id, params);
        } catch (SQLException e) {
            throw unreadablePool(e);
        }
    }

    private static Optional<Picked> takeAlone(Connection c, Scope scope, UUID id, Object... params) throws SQLException {
        c.setAutoCommit(false);
        try {
            Optional<Picked> picked = lockAndStamp(c, scope, id, params);
            c.commit();
            return picked;
        } catch (SQLException | RuntimeException failure) {
            c.rollback();
            throw failure;
        }
    }

    /** Two statements in one transaction, so the row stays ours between the wait and the second reading of the rule. */
    private static Optional<Picked> lockAndStamp(Connection c, Scope scope, UUID id, Object... params)
            throws SQLException {
        lock(c, id);
        return stamp(c, scope, id, params);
    }

    private static void lock(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(LOCK)) {
            ps.setObject(1, id);
            ps.execute();
        }
    }

    private static Optional<Picked> stamp(Connection c, Scope scope, UUID id, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(scope.take)) {
            ps.setObject(1, id);
            bind(ps, 2, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new Picked(id, rs.getString("label"), rs.getString("type"),
                                rs.getString("base_url"), rs.getString("api_key"), rs.getInt("secret_version")))
                        : Optional.empty();
            }
        }
    }

    /**
     * The member with its key decrypted; empty when it cannot be: a rotated keyset, a row restored from a backup taken
     * under another one, a broken binding to the row. Retired rather than only reported, because the answer is the same
     * as a vendor's refusal: nothing but an operator brings the key back.
     */
    private Optional<PoolMember> readable(Picked picked) {
        String secret;
        try {
            secret = encryption.decryptString(picked.ciphertext(), HarnessCredentialPool.aad(picked.id()));
        } catch (RuntimeException e) {
            LOG.errorf(e, "harness credential %s could not be decrypted; it leaves the pool until an"
                    + " operator replaces it", picked.id());
            refuseUnreadable(picked);
            return Optional.empty();
        }
        return Optional.of(new PoolMember(picked.id(), picked.label(), picked.type(), picked.baseUrl(), secret,
                picked.secretVersion()));
    }

    private void refuseUnreadable(Picked picked) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(REFUSE_UNREADABLE)) {
            ps.setObject(1, picked.id());
            ps.setString(2, picked.ciphertext());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + picked.id() + " could not be updated", e);
        }
    }

    private static void bind(PreparedStatement ps, int first, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(first + i, params[i]);
        }
    }

    /** Not an empty pool: answering "no key" for a read fault would send an operator to enter keys they already have. */
    private static IllegalStateException unreadablePool(SQLException e) {
        return new IllegalStateException("The harness credential pool could not be read", e);
    }
}
