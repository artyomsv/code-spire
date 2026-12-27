package dev.codespire.runworker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;

/** One case about the build stores a worker knows, on the real database. Every store has a random id and TEST keys. */
abstract class BuildStoreCase {
    static final String SECRET = "TEST-SECRET-NOT-REAL";

    @Inject
    BuildStores stores;

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    @Inject
    DataSource dataSource;

    private final List<UUID> made = new CopyOnWriteArrayList<>();

    @AfterEach
    void deleteStores() throws SQLException {
        for (UUID id : made) {
            try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM runworker.build_store WHERE id=?")) {
                ps.setObject(1, id);
                ps.executeUpdate();
            }
        }
    }

    UUID newId() {
        UUID id = UUID.randomUUID();
        made.add(id);
        return id;
    }

    static BuildStoreConnection connection(UUID id, long revision) {
        return new BuildStoreConnection(id, revision, "https://store.example.test", "", "test-builds", "TEST/builds", true,
                "TEST-KEY-" + revision, SECRET);
    }

    SealedBuildStore sealed(BuildStoreConnection store, String aad) {
        try {
            return new SealedBuildStore(store.id(), store.revision(),
                    encryption.encryptString(mapper.writeValueAsString(store), aad));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A store this worker was told of. */
    UUID knownStore() {
        UUID id = newId();
        stores.learn(sealed(connection(id, 1), "TEST-aad"), "TEST-aad");
        return id;
    }

    String accessKeyOf(UUID id) {
        return stores.find(id).orElseThrow(() -> new AssertionError("this worker does not know the store")).keys().accessKey();
    }
}
