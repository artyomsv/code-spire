package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the move says in the log about a key that does not pay, or that is stored twice, and what it does not say. */
@QuarkusTest
class ProviderKeyMoveWarningsTest extends ProviderKeyMoveFixture {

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
     * V159 linked a build key to one provider while another holds the same secret, at the same address or not. Both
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
     * V159 linked two build keys with one secret to two providers, and no provider held a key of its own. Only the first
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
        sql("DELETE FROM app_setting WHERE key = ?", ProviderKeyMove.COMPARED); // as V159 leaves an upgraded database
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
}
