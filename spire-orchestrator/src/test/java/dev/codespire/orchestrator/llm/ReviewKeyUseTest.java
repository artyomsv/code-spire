package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The key recorded for a review round, and when a later pick may replace it: only when it can no longer pay. */
@QuarkusTest
class ReviewKeyUseTest {

    private static final String SLOT = "TEST-commit";
    private static final String PROVIDER_NAME = "TEST-key-use";

    @Inject ReviewKeyUse keyUse;
    @Inject HarnessCredentialPool pool;
    @Inject DataSource dataSource;

    private String reviewId;
    private UUID provider;
    private UUID first;
    private UUID second;

    @BeforeEach
    void twoKeysOfOneProvider() throws SQLException {
        reviewId = "review::TEST-key-use/TEST-repo#" + UUID.randomUUID();
        provider = provider();
        first = key(provider);
        second = key(provider);
    }

    @AfterEach
    void removeOurs() throws SQLException {
        execute("DELETE FROM harness_credential WHERE provider_id IN (SELECT id FROM llm_provider WHERE name = ?)",
                PROVIDER_NAME); // the rows of review_key_use go with their key
        execute("DELETE FROM llm_provider WHERE name = ?", PROVIDER_NAME);
    }

    @Test
    void aRoundWithNoPickHasNoKey() {
        assertEquals(Optional.empty(), keyUse.keyOf(reviewId, SLOT));
    }

    @Test
    void eachSlotKeepsItsOwnKey() {
        keyUse.record(reviewId, SLOT, first);
        keyUse.record(reviewId, SLOT + "#run2", second);

        assertEquals(Optional.of(first), keyUse.keyOf(reviewId, SLOT));
        assertEquals(Optional.of(second), keyUse.keyOf(reviewId, SLOT + "#run2"));
        assertEquals(Optional.empty(), keyUse.keyOf(reviewId + "0", SLOT));
    }

    /** Two calls that picked at the same moment: the first record stays, and the second call is told whose it is. */
    @Test
    void aKeyThatCanPayIsNotReplaced() {
        assertEquals(first, keyUse.record(reviewId, SLOT, first));

        assertEquals(first, keyUse.record(reviewId, SLOT, second));

        assertEquals(Optional.of(first), keyUse.keyOf(reviewId, SLOT));
    }

    /** What a call is sent with is a fact, not a choice: a second send replaces it although the first key can pay. */
    @Test
    void theKeyOfACallsLastSendIsKept() {
        keyUse.recordSent(reviewId, SLOT + "@TEST-agent", first);

        keyUse.recordSent(reviewId, SLOT + "@TEST-agent", second);

        assertEquals(Optional.of(second), keyUse.keyOf(reviewId, SLOT + "@TEST-agent"));
        assertEquals(Optional.empty(), keyUse.keyOf(reviewId, SLOT), "the round's own key is not touched");
    }

    @Test
    void aRefusedKeyIsReplaced() {
        keyUse.record(reviewId, SLOT, first);
        pool.markRejected(first);

        assertEquals(second, keyUse.record(reviewId, SLOT, second));

        assertEquals(Optional.of(second), keyUse.keyOf(reviewId, SLOT));
    }

    @Test
    void aRestingKeyIsReplaced() {
        keyUse.record(reviewId, SLOT, first);
        pool.markRateLimited(first, Instant.now().plus(1, ChronoUnit.HOURS));

        keyUse.record(reviewId, SLOT, second);

        assertEquals(Optional.of(second), keyUse.keyOf(reviewId, SLOT));
    }

    /** The review's provider changed in the middle of the round: the old key can pay, but not for this provider. */
    @Test
    void aKeyOfAnotherProviderIsReplaced() throws SQLException {
        keyUse.record(reviewId, SLOT, first);
        UUID elsewhere = key(provider());

        keyUse.record(reviewId, SLOT, elsewhere);

        assertEquals(Optional.of(elsewhere), keyUse.keyOf(reviewId, SLOT));
    }

    private UUID provider() throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, ?, 'openai', 'https://llm.example.invalid', TRUE, FALSE)", id, PROVIDER_NAME);
        return id;
    }

    private static UUID key(UUID provider) {
        return TestPoolKeys.addTo(provider, "TEST-key-use-" + UUID.randomUUID(), "TEST-key");
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                ps.setObject(i + 1, parameters[i]);
            }
            ps.executeUpdate();
        }
    }
}
