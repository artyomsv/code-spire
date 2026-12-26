package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The build stores this worker was told of, by a command or by the list that the orchestrator repeats. A finished build
 * is read, and later deleted, with the newest keys of its store and not with those of its own command.
 */
@ApplicationScoped
public class BuildStores {

    private static final Logger LOG = Logger.getLogger(BuildStores.class);

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    /** The database gave no answer, so nobody knows what the store would say. */
    static final class Unread extends IllegalStateException {

        Unread(SQLException cause) {
            super("A build store could not be read or kept", cause);
        }
    }

    /**
     * Keeps a store, unless a newer revision of it is kept already. Never throws: a store that cannot be opened or
     * written is one this worker does not know.
     *
     * @param aad what the connection was encrypted for
     * @return false when the database failed, so that a later try can keep it
     */
    boolean learn(SealedBuildStore sealed, String aad) {
        try {
            keep(opened(sealed, aad));
            return true;
        } catch (RuntimeException | IOException | SQLException unusable) {
            // Without its text: that of a parser can hold a part of what it read, and that is the keys.
            LOG.warnf(WithoutText.of(unusable), "build store %s, revision %d: it could not be kept", sealed.id(),
                    sealed.revision());
            return !(unusable instanceof SQLException);
        }
    }

    /** Keeps what the list has, and removes only what the list says was deleted. */
    void apply(BuildStoresCurrent current) {
        for (SealedBuildStore store : current.stores()) {
            learn(store, SealedBuildStore.aadForList(store.id()));
        }
        for (UUID deleted : current.deleted()) {
            forget(deleted);
        }
    }

    /**
     * How to reach the store, or empty when this worker does not know it.
     *
     * @throws Unread when the database failed
     */
    Optional<StoreConnection> find(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT connection FROM runworker.build_store WHERE id=? AND deleted_at IS NULL")) {
            ps.setObject(1, id);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(connection(id, row.getBytes(1))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new Unread(e);
        }
    }

    /** Read in the claim's own transaction. */
    static boolean isKnown(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM runworker.build_store WHERE id=? AND deleted_at IS NULL")) {
            ps.setObject(1, id);
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }

    /** The outside of the message is not encrypted, so it must say the same as the inside. */
    private BuildStoreConnection opened(SealedBuildStore sealed, String aad) throws IOException {
        BuildStoreConnection open = mapper.readValue(encryption.decryptString(sealed.connection(), aad),
                BuildStoreConnection.class);
        if (!open.id().equals(sealed.id()) || open.revision() != sealed.revision()) {
            throw new IllegalArgumentException("the message names another store than its connection");
        }
        return open;
    }

    private void keep(BuildStoreConnection store) throws IOException, SQLException {
        byte[] sealed = encryption.encrypt(mapper.writeValueAsBytes(store), aadHere(store.id()));
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO runworker.build_store(id,revision,connection) VALUES (?,?,?)
                ON CONFLICT (id) DO UPDATE SET revision=EXCLUDED.revision,connection=EXCLUDED.connection,updated_at=now()
                WHERE runworker.build_store.deleted_at IS NULL AND runworker.build_store.revision < EXCLUDED.revision
                """)) {
            ps.setObject(1, store.id());
            ps.setLong(2, store.revision());
            ps.setBytes(3, sealed);
            ps.executeUpdate();
        }
    }

    /**
     * The row stays, without the keys: a command that was sent before the delete can arrive after it, and must not bring
     * the keys back. A store that this worker never heard of gets such a row too.
     */
    private void forget(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                """
                INSERT INTO runworker.build_store(id,revision,deleted_at) VALUES (?,1,now())
                ON CONFLICT (id) DO UPDATE SET connection=NULL,deleted_at=now(),updated_at=now()
                WHERE runworker.build_store.deleted_at IS NULL
                """)) {
            ps.setObject(1, id);
            if (ps.executeUpdate() == 1) {
                LOG.infof("build store %s: it was deleted, so its keys were removed here", id);
            }
        } catch (SQLException failure) {
            LOG.warnf(WithoutText.of(failure), "build store %s: its keys could not be removed; the next list removes them", id);
        }
    }

    private StoreConnection connection(UUID id, byte[] sealed) {
        try {
            BuildStoreConnection open = mapper.readValue(encryption.decrypt(sealed, aadHere(id)), BuildStoreConnection.class);
            return new StoreConnection(new StoreLocation(open.endpoint(), open.region(), open.bucket(), open.pathPrefix(),
                    open.pathStyle()), new StoreKeys(open.accessKey(), open.secretKey()));
        } catch (IOException | RuntimeException unreadable) {
            // Not chained, for the reason that learn names.
            throw new IllegalStateException("The connection of build store " + id + " could not be opened");
        }
    }

    private static String aadHere(UUID id) {
        return "worker-build-store:" + id;
    }
}
