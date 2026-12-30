package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DlqPayloadsTest {
    private final UUID id = UUID.randomUUID();
    private final DlqPayloads payloads = new DlqPayloads();

    DlqPayloadsTest() {
        payloads.mapper = new ObjectMapper();
        payloads.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "TEST-invalid\0", "{", "{\"type\":\"FollowUpPosted\"} trailing",
            "  {\"type\":\"TEST-unknown\",\"reviewId\":\"TEST-r\",\"threadRef\":{\"value\":\"TEST-t\"},"
                    + "\"commentId\":\"TEST-café\"}  \n"})
    void unrecognizedValuesSurviveWithoutReceiptMetadata(String value) {
        DlqPayloads.Sealed sealed = payloads.seal(id, value);
        assertNotEquals(value, sealed.ciphertext());
        assertEquals(value, payloads.open(id, sealed.ciphertext()));
        assertEquals("cs.commands", DlqTopics.forType(sealed.type()));
        assertEquals(value.contains("TEST-unknown") ? "TEST-unknown" : "", sealed.type());
        assertNull(sealed.reviewId());
        assertNull(sealed.threadRef());
        assertNull(sealed.commentId());
    }

    @Test
    void legacyIdentifiersFollowTheStoredTypeEvenWhenTheBodyDisagrees() {
        String value = """
                {"type":"FollowUpPosted","reviewId":"TEST-review","commentId":"TEST-comment"}
                """;
        DlqPayloads.Sealed sealed = payloads.sealLegacy(id, "ReviewGenerated", value);
        assertEquals("ReviewGenerated", sealed.type());
        assertNull(sealed.reviewId());
        assertNull(sealed.commentId());
        assertEquals(value, payloads.open(id, sealed.ciphertext()));
    }

    @Test
    void ciphertextIsBoundToThisFieldAndUuid() {
        String value = "  {\"type\":\"ReviewGenerated\",\"text\":\"TEST-雪\"}\n";
        DlqPayloads.Sealed sealed = payloads.seal(id, value);
        assertEquals("cs.results", DlqTopics.forType(sealed.type()));
        assertEquals(value, payloads.encryption.decryptString(sealed.ciphertext(), "dlq-entry:" + id + ":payload"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> payloads.open(UUID.randomUUID(), sealed.ciphertext()));
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains(sealed.ciphertext()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "4", "true", "{}", "[]", "\" \"", "\"TEST-\\u0000\"", "\"\\ud800\""})
    void unusableIdentifiersDoNotHideTheirValidSibling(String invalid) {
        String value = """
                {"type":"FollowUpPosted","reviewId":%s,"threadRef":{"value":"TEST-child"},"commentId":%s}
                """.formatted(invalid, invalid);
        DlqPayloads.Sealed sealed = payloads.seal(id, value);
        assertNull(sealed.reviewId());
        assertEquals("TEST-child", sealed.threadRef());
        assertNull(sealed.commentId());
        assertEquals(value, payloads.open(id, sealed.ciphertext()));
    }

    @Test
    void missingReviewAndMalformedThreadDoNotHideTheComment() {
        String value = """
                {"type":"FollowUpPosted","threadRef":"TEST-child","commentId":"TEST-comment"}
                """;
        DlqPayloads.Sealed sealed = payloads.seal(id, value);
        assertNull(sealed.reviewId());
        assertNull(sealed.threadRef());
        assertEquals("TEST-comment", sealed.commentId());
    }
}
