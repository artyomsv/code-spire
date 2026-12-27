package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.llm.LlmProviderRows;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Providers that still hold their own key, and what the pool holds after a move, for the tests of {@link ProviderKeyMove}.
 */
abstract class ProviderKeyMoveFixture {

    static final String URL = "https://TEST-move.example.test/v1";

    @Inject ProviderKeyMove move;
    @Inject ProviderKeys keys;
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;

    final List<UUID> providers = new ArrayList<>();
    final Map<UUID, String> othersKeys = new HashMap<>();

    /** One key of a provider as the pool stores it, with its secret decrypted under its own id. */
    record Moved(String label, String type, String baseUrl, boolean enabled, String secret) {
    }

    /** The move takes every provider of the database, so the keys other suites left are put aside and given back. */
    @BeforeEach
    void putOtherSuitesKeysAside() throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id, api_key FROM llm_provider WHERE api_key IS NOT NULL");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                othersKeys.put(rs.getObject(1, UUID.class), rs.getString(2));
            }
        }
        for (UUID other : othersKeys.keySet()) {
            sql("UPDATE llm_provider SET api_key = NULL WHERE id = ?", other);
        }
    }

    @AfterEach
    void removeOursAndGiveBack() throws SQLException {
        for (UUID provider : providers) {
            sql("DELETE FROM harness_credential WHERE provider_id = ?", provider);
            sql("DELETE FROM llm_provider WHERE id = ?", provider);
        }
        for (Map.Entry<UUID, String> other : othersKeys.entrySet()) {
            sql("UPDATE llm_provider SET api_key = ? WHERE id = ?", other.getValue(), other.getKey());
        }
    }

    static String aName() {
        return "TEST-move-" + UUID.randomUUID();
    }

    /** A switched-on provider; {@code secret} is null for one with no key of its own. */
    UUID provider(String name, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        providers.add(id);
        // Its age is its place in this list, so "first" does not depend on the clock.
        sql("INSERT INTO llm_provider (id, name, type, base_url, api_key, enabled, is_default, created_at)"
                        + " VALUES (?, ?, 'openai', ?, ?, TRUE, FALSE, now() + make_interval(secs => ?))",
                id, name, URL, secret == null ? null : encryption.encryptString(secret, LlmProviderRows.aad(id)),
                (double) providers.size());
        return id;
    }

    UUID poolKey(UUID provider, String label, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO harness_credential (id, label, type, base_url, api_key, provider_id)"
                        + " VALUES (?, ?, 'openai', ?, ?, ?)",
                id, label, URL, encryption.encryptString(secret, HarnessCredentialPool.aad(id)), provider);
        return id;
    }

    void leaveUnreadable(UUID provider) throws SQLException {
        sql("UPDATE llm_provider SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", provider);
    }

    String columnOf(UUID provider) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT api_key FROM llm_provider WHERE id = ?")) {
            ps.setObject(1, provider);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    List<Moved> keysOf(UUID provider) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT id, label, type, base_url, enabled, api_key FROM harness_credential
                 WHERE provider_id = ? AND erased_at IS NULL ORDER BY char_length(label), label
                """)) {
            ps.setObject(1, provider);
            try (ResultSet rs = ps.executeQuery()) {
                List<Moved> keys = new ArrayList<>();
                while (rs.next()) {
                    keys.add(new Moved(rs.getString("label"), rs.getString("type"), rs.getString("base_url"),
                            rs.getBoolean("enabled"), encryption.decryptString(rs.getString("api_key"),
                            HarnessCredentialPool.aad(rs.getObject("id", UUID.class)))));
                }
                return keys;
            }
        }
    }

    List<String> labelsOf(UUID provider) throws SQLException {
        return keysOf(provider).stream().map(Moved::label).toList();
    }

    void sql(String statement, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    /** Moves the keys and collects every log line of the move, with its parameters and any exception. */
    int movedWhileLogging(List<String> into) {
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord line) {
                into.add(line.getMessage() + Arrays.toString(line.getParameters()) + line.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        capture.setLevel(Level.ALL);
        Logger logger = Logger.getLogger(ProviderKeyMove.class.getName());
        logger.addHandler(capture);
        try {
            return move.moveAll();
        } finally {
            logger.removeHandler(capture);
        }
    }
}
