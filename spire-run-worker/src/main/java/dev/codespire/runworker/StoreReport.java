package dev.codespire.runworker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Optional;
import java.util.OptionalLong;

/** How the upload of a finished build ended, as the container that did it says: {@code stored} or {@code store_failed}. */
final class StoreReport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private long bytes = -1;

    private String failure;

    /** One line of a container's output; everything but the two events is passed over. */
    void accept(String line) {
        try {
            JsonNode node = JSON.readTree(line);
            if (node != null && node.isObject()) {
                accept(node);
            }
        } catch (JsonProcessingException plainText) {
            // The container may also write ordinary text.
        }
    }

    void accept(JsonNode node) {
        switch (node.path("event").asText("")) {
            case "stored" -> stored(node.path("bytes"));
            case "store_failed" -> failed(node.path("cause").asText(""));
            default -> { }
        }
    }

    private void stored(JsonNode size) {
        if (size.isIntegralNumber() && size.canConvertToLong() && size.longValue() >= 0) {
            bytes = size.longValue();
            failure = null;
        } else {
            failed("");
        }
    }

    private void failed(String cause) {
        bytes = -1;
        failure = cause.matches("[a-z_]{1,64}") ? cause : "other";
    }

    /** The size of the object that was sent. */
    OptionalLong bytes() {
        return bytes < 0 ? OptionalLong.empty() : OptionalLong.of(bytes);
    }

    Optional<String> failure() {
        return Optional.ofNullable(failure);
    }
}
