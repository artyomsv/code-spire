package dev.codespire.runworker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Optional;
import java.util.OptionalLong;

/**
 * What a unit says about a build for the build store: which bundle may go there ({@code store_bundle}, from the gate), and
 * how the upload ended ({@code stored} or {@code store_failed}).
 */
final class StoreReport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private long bytes = -1;

    private String failure;

    private String head;

    private String bundle;

    private boolean isLinkGiven;

    /** The unit's own gate got a link, so it is the one that sends, and nobody else does it again. */
    void linkGiven() {
        isLinkGiven = true;
    }

    boolean isLinkGiven() {
        return isLinkGiven;
    }

    /** The run worker gave nobody a link. */
    void notSent(String why) {
        failed(why);
    }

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
            case "store_bundle" -> bundle(node.path("head").asText(""), node.path("sha256").asText(""));
            case "stored" -> stored(node.path("bytes"));
            case "store_failed" -> failed(node.path("cause").asText(""));
            default -> { }
        }
    }

    private void bundle(String itsHead, String sha256) {
        boolean isNamed = itsHead.matches("[0-9a-f]{40}") && sha256.matches("[0-9a-f]{64}");
        head = isNamed ? itsHead : null;
        bundle = isNamed ? sha256 : null;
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

    /** The SHA-256 of the bundle that rebuilds this head alone; empty when the gate proved none for it. */
    Optional<String> bundleOf(String wantedHead) {
        return wantedHead.equals(head) ? Optional.of(bundle) : Optional.empty();
    }

    /** The size of the object that was sent. */
    OptionalLong bytes() {
        return bytes < 0 ? OptionalLong.empty() : OptionalLong.of(bytes);
    }

    Optional<String> failure() {
        return Optional.ofNullable(failure);
    }
}
