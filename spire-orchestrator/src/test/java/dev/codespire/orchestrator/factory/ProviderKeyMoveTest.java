package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.llm.LlmProviderRows;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Parameter;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The move of each provider's own key into the pool, called here: at the start of a new database it finds nothing. */
@QuarkusTest
class ProviderKeyMoveTest {

    private static final String URL = "https://TEST-move.example.test/v1";

    @Inject ProviderKeyMove move;
    @Inject ProviderKeys keys;
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;

    private final List<UUID> providers = new ArrayList<>();
    private final Map<UUID, String> othersKeys = new HashMap<>();

    /** One key of a provider as the pool stores it, with its secret decrypted under its own id. */
    private record Moved(String label, String type, String baseUrl, boolean enabled, String secret) {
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

    @Test
    void aKeyIsReadableUnderItsNewIdAndTheColumnIsEmpty() throws SQLException {
        String name = aName();
        UUID provider = provider(name, "TEST-secret");

        assertEquals(1, move.moveAll());

        assertNull(columnOf(provider));
        assertEquals(List.of(new Moved(name, "openai", URL, true, "TEST-secret")), keysOf(provider));
    }

    @Test
    void aSecondCallMovesNothing() throws SQLException {
        UUID provider = provider(aName(), "TEST-secret");
        assertEquals(1, move.moveAll());

        assertEquals(0, move.moveAll());

        assertEquals(1, keysOf(provider).size());
    }

    @Test
    void aSecretTheProviderAlreadyHoldsIsNotAddedTwice() throws SQLException {
        UUID provider = provider(aName(), "TEST-secret");
        String label = aName();
        poolKey(provider, label, "TEST-secret");

        assertEquals(1, move.moveAll());

        assertNull(columnOf(provider));
        assertEquals(List.of(new Moved(label, "openai", URL, true, "TEST-secret")), keysOf(provider));
    }

    /**
     * An operator switched the pool's copy off, or the vendor refused it, while the provider's own copy still paid for
     * reviews. The move respects that state, so the log must say why the reviews have no key now.
     */
    @Test
    void aSecretWhosePoolKeyIsOutOfUseIsNamedInTheLogAndLeftAsItIs() throws SQLException {
        for (String outOfUse : List.of("enabled = FALSE", "rejected_at = now()")) {
            String name = aName();
            String secret = aSecret();
            UUID provider = provider(name, secret);
            String label = aName();
            UUID key = poolKey(provider, label, secret);
            // Its failed check is no second reason to look at it.
            sql("UPDATE llm_provider SET last_check_ok = FALSE WHERE id = ?", provider);
            sql("UPDATE harness_credential SET " + outOfUse + " WHERE id = ?", key);
            List<String> logged = new ArrayList<>();

            assertEquals(1, movedWhileLogging(logged));

            assertNull(columnOf(provider));
            assertEquals(List.of(label), labelsOf(provider), outOfUse);
            assertEquals(1, logged.stream().filter(line -> line.contains(name) && line.contains(label)).count(),
                    outOfUse + ": " + String.join("\n", logged));
            assertTrue(logged.stream().noneMatch(line -> line.contains(secret)), String.join("\n", logged));
        }
    }

    /**
     * The key was known to be refused, and the pool has no such mark. The move does not set one, because the check can
     * be old, so the log names the key.
     */
    @Test
    void aProviderWhoseLastCheckWasRefusedIsNamedInTheLogAndItsKeyIsNotMarked() throws SQLException {
        String name = aName();
        UUID provider = provider(name, aSecret());
        sql("UPDATE llm_provider SET last_check_ok = FALSE WHERE id = ?", provider);
        List<String> logged = new ArrayList<>();

        assertEquals(1, movedWhileLogging(logged));

        assertEquals(1, linesWith(logged, name).size(), String.join("\n", logged));
        assertTrue(linesWith(logged, name).getFirst().contains("last check"), String.join("\n", logged));
        assertNull(keys.list(provider).getFirst().rejectedAt());
    }

    /** Null is never checked and true is accepted: neither is worth a line. */
    @Test
    void aProviderWithNoRefusedCheckIsNotNamed() throws SQLException {
        String unchecked = aName();
        provider(unchecked, aSecret());
        String accepted = aName();
        sql("UPDATE llm_provider SET last_check_ok = TRUE WHERE id = ?", provider(accepted, aSecret()));
        List<String> logged = new ArrayList<>();

        assertEquals(2, movedWhileLogging(logged));

        assertEquals(List.of(), linesWith(logged, unchecked));
        assertEquals(List.of(), linesWith(logged, accepted));
    }

    @Test
    void aSecretWhosePoolKeyIsUsableRaisesNoWarning() throws SQLException {
        String name = aName();
        String secret = aSecret();
        UUID provider = provider(name, secret);
        poolKey(provider, aName(), secret);
        List<String> logged = new ArrayList<>();

        assertEquals(1, movedWhileLogging(logged));

        assertTrue(logged.stream().noneMatch(line -> line.contains(name)), String.join("\n", logged));
    }

    /**
     * V157 linked a build key to one provider while another holds the same secret, at the same address or not. Both
     * keep their copy, because repositories name the provider that pays; the log says that a budget counts one of them.
     */
    @Test
    void theSameSecretUnderAnotherProviderIsMovedAndBothAreNamed() throws SQLException {
        String secret = aSecret();
        String otherName = aName();
        UUID other = provider(otherName, null);
        String otherLabel = aName();
        UUID otherKey = poolKey(other, otherLabel, secret);
        sql("UPDATE harness_credential SET enabled = FALSE WHERE id = ?", otherKey); // it can be switched on later
        String name = aName();
        UUID provider = provider(name, secret);
        List<String> logged = new ArrayList<>();

        assertEquals(1, movedWhileLogging(logged));

        assertEquals(List.of(name), labelsOf(provider));
        assertEquals(List.of(otherLabel), labelsOf(other));
        assertCopiesNamed(logged, List.of(name, otherName, otherLabel));
        assertTrue(linesWith(logged, secret).isEmpty(), "the secret must not be in the log");
    }

    /** Neither secret is in the pool when the move starts. They share a name, so the label has to come from the move. */
    @Test
    void twoProvidersThatHoldOneSecretAreBothNamed() throws SQLException {
        String secret = aSecret();
        String name = aName();
        UUID first = provider(name, secret);
        UUID second = provider(name, secret);
        List<String> logged = new ArrayList<>();

        assertEquals(2, movedWhileLogging(logged));

        assertEquals(List.of(name), labelsOf(first));
        assertEquals(List.of(name + " (2)"), labelsOf(second));
        assertCopiesNamed(logged, List.of(name, name + " (2)"));
        assertTrue(linesWith(logged, secret).isEmpty(), "the secret must not be in the log");
    }

    /** The same text at another vendor is another account, so no budget is split. */
    @Test
    void theSameSecretAtAnotherVendorIsNoCopy() throws SQLException {
        String secret = aSecret();
        UUID other = provider(aName(), null);
        sql("UPDATE harness_credential SET type = 'anthropic' WHERE id = ?", poolKey(other, aName(), secret));
        String name = aName();
        provider(name, secret);
        List<String> logged = new ArrayList<>();

        assertEquals(1, movedWhileLogging(logged));

        assertEquals(List.of(), linesWith(logged, name));
    }

    /**
     * V157 linked two build keys with one secret to two providers, and no provider held a key of its own. Only the first
     * start says so: a comparison decrypts every key, so it is not done at each restart.
     */
    @Test
    void twoBuildKeysWithOneSecretAreNamedOnceEver() throws SQLException {
        String secret = aSecret();
        String name = aName();
        String label = aName();
        poolKey(provider(name, null), label, secret);
        String otherName = aName();
        String otherLabel = aName();
        poolKey(provider(otherName, null), otherLabel, secret);
        sql("DELETE FROM app_setting WHERE key = ?", ProviderKeyMove.COMPARED); // as V157 leaves an upgraded database
        List<String> first = new ArrayList<>();

        assertEquals(0, movedWhileLogging(first), "no provider held a key");

        // Another suite's keys may be copies of each other too, so only ours are counted.
        assertCopiesNamed(linesWith(first, label), List.of(name, label, otherName, otherLabel));
        assertTrue(linesWith(first, secret).isEmpty(), "the secret must not be in the log");
        List<String> second = new ArrayList<>();
        assertEquals(0, movedWhileLogging(second));
        assertEquals(List.of(), linesWith(second, "stored twice"));
    }

    /** A held key that cannot be read stays for good, and must not make every start decrypt the whole pool. */
    @Test
    void anUnreadableHeldKeyDoesNotMakeEveryStartReadThePool() throws SQLException {
        move.moveAll(); // the comparison of the first start is done
        UUID provider = provider(aName(), null);
        leaveUnreadable(provider);
        UUID witness = poolKey(provider, aName(), "TEST-secret");
        sql("UPDATE harness_credential SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", witness);
        List<String> logged = new ArrayList<>();

        assertEquals(0, movedWhileLogging(logged));

        assertEquals(List.of(), linesWith(logged, witness.toString()), "reading the pool would name this key");
    }

    private static void assertCopiesNamed(List<String> logged, List<String> names) {
        List<String> copies = linesWith(logged, "stored twice");
        assertEquals(1, copies.size(), String.join("\n", logged));
        names.forEach(name -> assertTrue(copies.getFirst().contains(name), name + " in " + copies.getFirst()));
    }

    private static List<String> linesWith(List<String> logged, String text) {
        return logged.stream().filter(line -> line.contains(text)).toList();
    }

    /** Of this test alone: a key another suite left with the same text would be a copy. */
    private static String aSecret() {
        return "TEST-secret-" + UUID.randomUUID();
    }

    /** Two providers may share a name; two live keys may not share a label. */
    @Test
    void aTakenLabelGetsTheNextFreeNumber() throws SQLException {
        String name = aName();
        UUID first = provider(name, "TEST-secret-1");
        poolKey(first, name, "TEST-secret-0");
        UUID second = provider(name, "TEST-secret-2");

        assertEquals(2, move.moveAll());

        assertEquals(List.of(name, name + " (2)"), labelsOf(first));
        assertEquals(List.of(name + " (3)"), labelsOf(second));
    }

    @Test
    void theNameOfAnErasedKeyIsFree() throws SQLException {
        String name = aName();
        UUID provider = provider(name, "TEST-secret");
        UUID erased = poolKey(provider, name, "TEST-secret");
        sql("UPDATE harness_credential SET enabled = FALSE, api_key = NULL, erased_at = now() WHERE id = ?", erased);

        assertEquals(1, move.moveAll());

        assertEquals(List.of(new Moved(name, "openai", URL, true, "TEST-secret")), keysOf(provider));
    }

    /** A provider's name holds 255 characters and a label 128: a long name must not stop the start. */
    @Test
    void aNameLongerThanALabelIsCutWithItsNumberKept() throws SQLException {
        String name = (aName() + "x".repeat(255)).substring(0, 255);
        UUID first = provider(name, "TEST-secret-1");
        UUID second = provider(name, "TEST-secret-2");

        assertEquals(2, move.moveAll());

        assertEquals(List.of(name.substring(0, 128)), labelsOf(first));
        assertEquals(List.of(name.substring(0, 124) + " (2)"), labelsOf(second));
    }

    /** The provider's own state blocks the key, so switching the provider on is all it takes to use it again. */
    @Test
    void aSwitchedOffProviderKeepsItsKeySwitchedOn() throws SQLException {
        String name = aName();
        UUID provider = provider(name, "TEST-secret");
        sql("UPDATE llm_provider SET enabled = FALSE WHERE id = ?", provider);

        assertEquals(1, move.moveAll());

        assertEquals(List.of(new Moved(name, "openai", URL, true, "TEST-secret")), keysOf(provider));
    }

    @Test
    void anUndecryptableSecretStaysAndTheOthersMove() throws SQLException {
        String brokenName = aName();
        UUID broken = provider(brokenName, null);
        // Encrypted for another row, so it is real ciphertext that this row's id does not open.
        String ciphertext = encryption.encryptString("TEST-broken-secret", LlmProviderRows.aad(UUID.randomUUID()));
        sql("UPDATE llm_provider SET api_key = ? WHERE id = ?", ciphertext, broken);
        UUID later = provider(aName(), "TEST-later-secret");
        List<String> logged = new ArrayList<>();

        assertEquals(1, movedWhileLogging(logged));

        assertEquals(ciphertext, columnOf(broken));
        assertEquals(List.of(), keysOf(broken));
        assertNull(columnOf(later));
        assertEquals("TEST-later-secret", keysOf(later).getFirst().secret());
        assertTrue(logged.stream().anyMatch(line -> line.contains(brokenName)), "the log must name the provider");
        assertTrue(logged.stream().noneMatch(line -> line.contains(ciphertext) || line.contains("-secret")),
                String.join("\n", logged));
        assertTrue(logged.stream().noneMatch(line -> line.contains("no usable key")),
                "the move did not look for the provider's other keys, so it must not say there are none");
    }

    /** The error repeats at every start, so entering a secret must end it; a change of the settings enters none. */
    @Test
    void aNewSecretRemovesTheOneThatCouldNotBeMoved() throws SQLException {
        UUID provider = provider(aName(), null);
        String label = aName();
        UUID key = poolKey(provider, label, "TEST-secret");

        leaveUnreadable(provider);
        keys.update(TestPoolKeys.at(provider), key, new ProviderKeys.KeyInput(label, null, null, null));
        assertEquals("TEST-not-a-ciphertext", columnOf(provider), "no secret was entered");

        keys.update(TestPoolKeys.at(provider), key, new ProviderKeys.KeyInput(label, "TEST-replaced", null, null));
        assertNull(columnOf(provider), "a replaced secret");

        leaveUnreadable(provider);
        keys.add(TestPoolKeys.at(provider), new ProviderKeys.KeyInput(aName(), "TEST-added", null, null));
        assertNull(columnOf(provider), "an added key");
    }

    private void leaveUnreadable(UUID provider) throws SQLException {
        sql("UPDATE llm_provider SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", provider);
    }

    @Test
    void anUndecryptablePoolKeyDoesNotStopTheMove() throws SQLException {
        UUID provider = provider(aName(), "TEST-secret");
        UUID unreadable = poolKey(provider, aName(), "TEST-other");
        sql("UPDATE harness_credential SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", unreadable);

        assertEquals(1, move.moveAll());

        assertNull(columnOf(provider));
        sql("DELETE FROM harness_credential WHERE id = ?", unreadable);
        assertEquals("TEST-secret", keysOf(provider).getFirst().secret());
    }

    /** Both wait for the lock a third orchestrator holds, then run one after the other. */
    @Test
    void twoOrchestratorsStartingTogetherLeaveOneKey() throws Exception {
        UUID provider = provider(aName(), "TEST-secret");
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                lock.setLong(1, ProviderKeyMove.MOVE_LOCK);
                lock.execute();
            }
            CompletableFuture<Integer> one = CompletableFuture.supplyAsync(move::moveAll);
            CompletableFuture<Integer> two = CompletableFuture.supplyAsync(move::moveAll);

            assertThrows(TimeoutException.class, () -> CompletableFuture.anyOf(one, two).get(1, TimeUnit.SECONDS),
                    "neither may read a key while another orchestrator moves them");
            other.commit();
            assertEquals(1, one.get(30, TimeUnit.SECONDS) + two.get(30, TimeUnit.SECONDS));
        }
        assertEquals(1, keysOf(provider).size());
    }

    /** Without this run an upgraded deployment has every key in the old place and none in the pool. */
    @Test
    void theStartupRunMovesTheKeys() throws SQLException, NoSuchMethodException {
        String name = aName();
        UUID provider = provider(name, "TEST-secret");

        move.onStart(new StartupEvent());

        assertNull(columnOf(provider));
        assertEquals(List.of(new Moved(name, "openai", URL, true, "TEST-secret")), keysOf(provider));
        assertNotNull(startupParameter().getAnnotation(Observes.class), "nothing calls it when it observes nothing");
    }

    private static Parameter startupParameter() throws NoSuchMethodException {
        return ProviderKeyMove.class.getDeclaredMethod("onStart", StartupEvent.class).getParameters()[0];
    }

    /** The scheduler starts at {@code PLATFORM_BEFORE} and the channels later: neither may find a key half moved. */
    @Test
    void theMoveRunsBeforeAnythingThatAsksForAKey() throws NoSuchMethodException {
        Priority priority = startupParameter().getAnnotation(Priority.class);

        assertNotNull(priority);
        assertTrue(priority.value() < Interceptor.Priority.PLATFORM_BEFORE);
    }

    private static String aName() {
        return "TEST-move-" + UUID.randomUUID();
    }

    /** A switched-on provider; {@code secret} is null for one with no key of its own. */
    private UUID provider(String name, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        providers.add(id);
        // Its age is its place in this list, so "first" does not depend on the clock.
        sql("INSERT INTO llm_provider (id, name, type, base_url, api_key, enabled, is_default, created_at)"
                        + " VALUES (?, ?, 'openai', ?, ?, TRUE, FALSE, now() + make_interval(secs => ?))",
                id, name, URL, secret == null ? null : encryption.encryptString(secret, LlmProviderRows.aad(id)),
                (double) providers.size());
        return id;
    }

    private UUID poolKey(UUID provider, String label, String secret) throws SQLException {
        UUID id = UUID.randomUUID();
        sql("INSERT INTO harness_credential (id, label, type, base_url, api_key, provider_id)"
                        + " VALUES (?, ?, 'openai', ?, ?, ?)",
                id, label, URL, encryption.encryptString(secret, HarnessCredentialPool.aad(id)), provider);
        return id;
    }

    private String columnOf(UUID provider) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT api_key FROM llm_provider WHERE id = ?")) {
            ps.setObject(1, provider);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private List<Moved> keysOf(UUID provider) throws SQLException {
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

    private List<String> labelsOf(UUID provider) throws SQLException {
        return keysOf(provider).stream().map(Moved::label).toList();
    }

    private void sql(String statement, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    /** Moves the keys and collects every log line of the move, with its parameters and any exception. */
    private int movedWhileLogging(List<String> into) {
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
