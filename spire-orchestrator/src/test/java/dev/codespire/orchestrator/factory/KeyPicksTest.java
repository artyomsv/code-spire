package dev.codespire.orchestrator.factory;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.PoolMember;
import dev.codespire.orchestrator.factory.HarnessCredentialPool.Selection;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What a pick does when the key it found changes under it: while it waits for the row, and while it reads the secret. */
@QuarkusTest
class KeyPicksTest {

    @Inject
    HarnessCredentialPool pool;

    @Inject
    ProviderKeys keys;

    @Inject
    EncryptionService encryption;

    @Inject
    DataSource dataSource;

    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void aProvider() throws SQLException {
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-key-picks', 'openai', 'https://old.example.invalid', TRUE, FALSE)", provider);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        TestPoolKeys.forgetSpending(dataSource);
        execute("DELETE FROM harness_credential WHERE provider_id = ?", provider);
        execute("DELETE FROM llm_provider WHERE id = ?", provider);
    }

    /** The budget was lowered below what the key spent, and committed only while the pick waited. */
    @Test
    void aBudgetLoweredWhileAPickWaitsStopsTheKey() throws Exception {
        UUID key = keyThatSpent();

        Selection selection = pickDuring("UPDATE harness_credential SET budget_millicents = 1 WHERE id = ?", key);

        assertEquals(new Selection.OverBudget(TestPoolKeys.resetOf(provider, key)), selection);
    }

    /** A work item picks its key inside the transaction that claims its build, and commits both together. */
    @Test
    void aPickInsideACallersTransactionIsCommittedWithIt() throws SQLException {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");

        Selection selection = QuarkusTransaction.requiringNew().call(() -> pool.selectForProvider(provider));

        assertEquals(key, assertInstanceOf(Selection.Chosen.class, selection).member().id());
        assertEquals(1, count("SELECT count(*) FROM harness_credential WHERE id = ? AND last_used_at IS NOT NULL", key));
    }

    /** The claim did not happen, so the key was not used and keeps its turn. */
    @Test
    void aPickInsideACallersTransactionIsUndoneWithIt() throws SQLException {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");

        AtomicReference<Selection> selection = new AtomicReference<>();
        assertThrows(RuntimeException.class, () -> QuarkusTransaction.requiringNew().run(() -> {
            selection.set(pool.selectForProvider(provider));
            throw new IllegalStateException("TEST: the claim fails after the pick");
        }));

        assertInstanceOf(Selection.Chosen.class, selection.get());

        assertEquals(1, count("SELECT count(*) FROM harness_credential WHERE id = ? AND last_used_at IS NULL", key));
    }

    /** The caller's transaction began before the change, and the rule is still read again after the wait. */
    @Test
    void aBudgetLoweredWhileACallersTransactionWaitsStopsTheKey() throws Exception {
        UUID key = keyThatSpent();

        Selection selection = pickDuring("UPDATE harness_credential SET budget_millicents = 1 WHERE id = ?", key,
                () -> QuarkusTransaction.requiringNew().call(() -> pool.selectForProvider(provider)));

        assertEquals(new Selection.OverBudget(TestPoolKeys.resetOf(provider, key)), selection);
    }

    @Test
    void aKeyRefusedWhileAPickWaitsIsPassedOverForTheNextOne() throws Exception {
        UUID first = TestPoolKeys.addTo(provider, label(), "TEST-key");
        UUID second = TestPoolKeys.addTo(provider, label(), "TEST-other-key");
        execute("UPDATE harness_credential SET last_used_at = now() WHERE id = ?", second);

        Selection selection = pickDuring("UPDATE harness_credential SET rejected_at = now() WHERE id = ?", first);

        assertEquals(second, assertInstanceOf(Selection.Chosen.class, selection).member().id());
    }

    /** The key found first qualified; its provider moved before its row was free. */
    @Test
    void aProviderMovedWhileAPickWaitsStopsTheKey() throws Exception {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");

        Selection selection = pickDuring("WITH moved AS (UPDATE llm_provider SET base_url = 'https://new.example.invalid'"
                + " WHERE id = '" + provider + "') UPDATE harness_credential SET updated_at = now() WHERE id = ?", key);

        assertEquals(new Selection.AddressChanged(1), selection);
    }

    /** The new secret was entered for a new address, so it must not be handed out with the old one. */
    @Test
    void aSecretReplacedWhileAPickWaitsComesWithItsOwnAddress() throws Exception {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");
        String replaced = encryption.encryptString("TEST-new-key", HarnessCredentialPool.aad(key));

        PoolMember member = assertInstanceOf(Selection.Chosen.class, pickDuring("WITH moved AS (UPDATE llm_provider"
                + " SET base_url = 'https://new.example.invalid' WHERE id = '" + provider + "')"
                + " UPDATE harness_credential SET api_key = '" + replaced + "', base_url = 'https://new.example.invalid'"
                + " WHERE id = ?", key)).member();

        assertEquals("TEST-new-key", member.apiKey());
        assertEquals("https://new.example.invalid", member.baseUrl());
        assertEquals(2, member.secretVersion(), "a replaced secret has a new version");
    }

    /** An operator enters a working secret between the failed reading of the old one and the mark for it. */
    @Test
    void aSecretEnteredWhileTheOldOneCouldNotBeReadIsNotMarked() throws SQLException {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");
        execute("UPDATE harness_credential SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", key);
        KeyPicks picks = new KeyPicks();
        picks.dataSource = dataSource;
        picks.encryption = new EncryptionService(EncryptionService.generateKeysetBase64()) {
            @Override
            public String decryptString(String ciphertext, String aad) {
                if (ciphertext.equals("TEST-not-a-ciphertext")) {
                    keys.update(TestPoolKeys.at(provider), key,
                            new ProviderKeys.KeyInput(label(), "TEST-new-key", null, null));
                    throw new IllegalStateException("TEST: the old secret cannot be read");
                }
                return encryption.decryptString(ciphertext, aad);
            }
        };

        PoolMember member = picks.pick(KeyPicks.Scope.PROVIDER, provider).orElseThrow();

        assertEquals("TEST-new-key", member.apiKey());
        assertEquals(0, count("SELECT count(*) FROM harness_credential WHERE id = ? AND rejected_at IS NOT NULL", key));
    }

    /** With nothing entered meanwhile the unreadable key leaves the pool, or every pick would find it again. */
    @Test
    void anUnreadableKeyLeavesThePoolAndTheNextOnePays() throws SQLException {
        UUID unreadable = TestPoolKeys.addTo(provider, label(), "TEST-key");
        execute("UPDATE harness_credential SET api_key = 'TEST-not-a-ciphertext' WHERE id = ?", unreadable);
        UUID good = TestPoolKeys.addTo(provider, label(), "TEST-other-key");
        execute("UPDATE harness_credential SET last_used_at = now() WHERE id = ?", good);

        assertEquals(good, assertInstanceOf(Selection.Chosen.class, pool.selectForProvider(provider)).member().id());

        assertEquals(1, count("SELECT count(*) FROM harness_credential WHERE id = ? AND rejected_at IS NOT NULL",
                unreadable));
    }

    private Selection pickDuring(String change, UUID key) throws Exception {
        return pickDuring(change, key, () -> pool.selectForProvider(provider));
    }

    /** Runs a change of one key without a commit, starts a pick, sees it wait, and commits. */
    private Selection pickDuring(String change, UUID key, Supplier<Selection> pick) throws Exception {
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement ps = other.prepareStatement(change)) {
                ps.setObject(1, key);
                ps.executeUpdate();
            }
            CompletableFuture<Selection> picking = CompletableFuture.supplyAsync(pick);
            assertThrows(TimeoutException.class, () -> picking.get(1, TimeUnit.SECONDS), "the pick waits for the row");
            other.commit();
            return picking.get(30, TimeUnit.SECONDS);
        }
    }

    /** One millicent spent and no budget, so it can pay. */
    private UUID keyThatSpent() throws SQLException {
        UUID key = TestPoolKeys.addTo(provider, label(), "TEST-key");
        TestPoolKeys.spendBudget(dataSource, key);
        execute("UPDATE harness_credential SET budget_millicents = NULL WHERE id = ?", key);
        return key;
    }

    private static String label() {
        return "TEST-key-picks-" + UUID.randomUUID();
    }

    private int count(String sql, UUID id) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private void execute(String sql, Object... params) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
