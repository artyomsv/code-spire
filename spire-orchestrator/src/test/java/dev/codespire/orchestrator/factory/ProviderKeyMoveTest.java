package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.llm.LlmProviderRows;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Parameter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The move of each provider's own key into the pool, called here: at the start of a new database it finds nothing. */
@QuarkusTest
class ProviderKeyMoveTest extends ProviderKeyMoveFixture {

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

    /** A restored keyset lets a later start read the key. Its provider moved meanwhile, and the key must not follow. */
    @Test
    void aKeyMovedAtALaterStartBelongsToTheAddressItWasInUseAt() throws SQLException {
        String name = aName();
        UUID provider = provider(name, "TEST-secret");
        sql("UPDATE llm_provider SET api_key_base_url = base_url WHERE id = ?", provider); // as V159 does
        TestPoolKeys.moveTo(provider, "https://TEST-moved.example.test/v1");

        assertEquals(1, move.moveAll());

        assertEquals(List.of(new Moved(name, "openai", URL, true, "TEST-secret")), keysOf(provider));
        assertTrue(keys.list(provider).getFirst().waitsForCheck());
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
}
