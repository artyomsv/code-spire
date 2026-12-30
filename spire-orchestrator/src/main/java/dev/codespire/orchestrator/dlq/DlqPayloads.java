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
        JsonNode document = parse(payload);
        String type = document.path("type").asText("");
        if (!storable(type)) type = "";
        JsonNode followUp = "FollowUpPosted".equals(type) ? document : MissingNode.getInstance();
        String review = identifier(followUp.path("reviewId"));
        String thread = identifier(followUp.path("threadRef").path("value"));
        String comment = identifier(followUp.path("commentId"));
        try {
            return new Sealed(encryption.encryptString(payload, aad(id)), type, review, thread, comment);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to encrypt dead-letter payload");
        }
    }

    String open(UUID id, String ciphertext) {
        try {
            return encryption.decryptString(ciphertext, aad(id));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to decrypt dead-letter payload");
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
