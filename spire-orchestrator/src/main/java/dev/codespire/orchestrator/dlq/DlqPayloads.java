package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Only the routing discriminator and follow-up receipt identifiers leave the wire value in clear. */
@ApplicationScoped
class DlqPayloads {

    record Sealed(String ciphertext, String type, String reviewId, String threadRef, String commentId) {}

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    Sealed seal(UUID id, String payload) {
        // A Kafka tombstone must reach the payload NOT NULL constraint as SQL NULL.
        if (payload == null) return new Sealed(null, "", null, null, null);
        JsonNode document = parse(payload);
        String type = document.path("type").asText("");
        if (!storable(type)) type = "";
        return seal(id, payload, metadata(type, document));
    }

    /** V112 used the stored discriminator, even when the document omitted it. */
    Sealed sealLegacy(UUID id, String type, String payload) {
        return seal(id, payload, metadata(type, parse(payload)));
    }

    private record Metadata(String type, String review, String thread, String comment) {}

    private static Metadata metadata(String type, JsonNode document) {
        JsonNode followUp = "FollowUpPosted".equals(type) ? document : MissingNode.getInstance();
        return new Metadata(type, identifier(followUp.path("reviewId")),
                identifier(followUp.path("threadRef").path("value")), identifier(followUp.path("commentId")));
    }

    private Sealed seal(UUID id, String payload, Metadata metadata) {
        try {
            return new Sealed(encryption.encryptString(payload, aad(id)), metadata.type(),
                    metadata.review(), metadata.thread(), metadata.comment());
        } catch (RuntimeException failure) {
            throw new DlqStorageFailure("Failed to encrypt dead-letter payload", id, failure);
        }
    }

    String open(UUID id, String ciphertext) {
        try {
            return encryption.decryptString(ciphertext, aad(id));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to decrypt dead-letter payload " + id);
        }
    }

    private static String aad(UUID id) {
        return "dlq-entry:" + id.toString() + ":payload";
    }

    private JsonNode parse(String payload) {
        try {
            JsonNode node = mapper.readerFor(JsonNode.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(payload);
            return node == null ? MissingNode.getInstance() : node;
        } catch (JsonProcessingException invalid) {
            return MissingNode.getInstance();
        }
    }

    private static String identifier(JsonNode field) {
        String value = field.textValue();
        return value != null && !value.isBlank() && storable(value) ? value : null;
    }

    private static boolean storable(String value) {
        return value.indexOf(0) < 0 && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }
}
