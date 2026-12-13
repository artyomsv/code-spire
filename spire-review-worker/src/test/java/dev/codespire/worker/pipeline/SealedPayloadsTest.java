package dev.codespire.worker.pipeline;

import dev.codespire.encryption.EncryptionService;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which idempotency rows are sealed, and the seal itself (artyomsv/code-spire#529). */
class SealedPayloadsTest {

    private static final String JSON = "{\"summary\":\"TEST\",\"findings\":[]}";

    private final SealedPayloads sealing = new SealedPayloads(
            EncryptionService.fromConfig(Optional.of(EncryptionService.generateKeysetBase64())));

    private static CommentIdempotencyStore.Slot slot(String key) {
        return new CommentIdempotencyStore.Slot("review::TEST/repo#1", "abc", key);
    }

    @Test
    void theReviewPayloadKeysAreSealedAndNothingElse() {
        for (String key : new String[] {"LLM", "LLM:reconcile", "LLM@" + "a".repeat(40), "harness:prepare#2",
                "harness:finish#2", "harness:declined#2"}) {
            assertTrue(SealedPayloads.isPayload(key), key);
        }
        for (String key : new String[] {"SUMMARY", "REVIEW", "LLM:agent:security#1", "LLM:combined#1",
                "harness:rules#2", "harness:agents#2", "src/A.java:7:NEW", "LABEL", "LLM@notes.md:12:NEW",
                "harness:prepare#1:3:NEW", "LLM:12:NEW"}) {
            assertFalse(SealedPayloads.isPayload(key), key);
        }
        assertFalse(SealedPayloads.isPayload(null));
    }

    @Test
    void theSqlFormUsesTheSamePattern() {
        assertEquals("anchor_key ~ '" + SealedPayloads.KEY_REGEX + "'", SealedPayloads.SQL_KEYS);
        assertFalse(SealedPayloads.KEY_REGEX.contains("'"), "the pattern quotes safely in SQL");
    }

    @Test
    void aPayloadThatCannotBeOpenedIsNullForAListAndAnErrorForItsReader() {
        String stored = sealing.sealed(slot("LLM"), JSON);
        assertNull(sealing.openedOrNull(slot("LLM:reconcile"), stored));
        assertThrows(IllegalStateException.class, () -> sealing.opened(slot("LLM:reconcile"), stored));
    }

    @Test
    void aPayloadIsSealedAndOpensToTheSameJson() {
        String stored = sealing.sealed(slot("LLM"), JSON);
        assertFalse(SealedPayloads.isPlain(stored), "no plain JSON at rest");
        assertEquals(JSON, sealing.opened(slot("LLM"), stored));
    }

    @Test
    void aRefIsStoredAsItIs() {
        assertSame("c-991", sealing.sealed(slot("SUMMARY"), "c-991"));
        assertSame("c-991", sealing.opened(slot("SUMMARY"), "c-991"));
        assertNull(sealing.sealed(slot("LLM"), null));
        assertNull(sealing.opened(slot("LLM"), null));
    }

    @Test
    void aPlainRowWrittenBeforeSealingStillReads() {
        assertSame(JSON, sealing.opened(slot("LLM"), JSON));
        assertSame("[]", sealing.opened(slot("harness:declined#1"), "[]"));
        assertSame(SealedPayloads.LEGACY_MARKER, sealing.opened(slot("LLM"), SealedPayloads.LEGACY_MARKER),
                "the first workers' marker reads as it is, and ReviewWorker skips it");
    }

    @Test
    void aSealedPayloadMovedToAnotherRowDoesNotOpenAndIsNotRetried() {
        String stored = sealing.sealed(slot("LLM"), JSON);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> sealing.opened(slot("LLM:reconcile"), stored));
        assertNull(e.getCause(), "no cause: a cause would read as retryable");
        assertTrue(e.getMessage().contains("spire.encryption.keyset"), e.getMessage());
    }
}
