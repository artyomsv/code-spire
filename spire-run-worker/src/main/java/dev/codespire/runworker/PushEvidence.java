package dev.codespire.runworker;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

/**
 * What a publisher's lines prove about a push (artyomsv/code-spire#626). Only the publisher's own word proves that nothing
 * was pushed: a failure at one checkpoint says nothing of the checkpoint before it, whose line may be lost.
 */
final class PushEvidence {

    /** A failure of one bundle, after which the publisher reads on: it is not the end. */
    private static final String BUNDLE_UNREADABLE = "BUNDLE_UNREADABLE";

    /**
     * Causes that can come after the forge took a push: the answer was lost, the publisher stopped at an unknown point, or
     * the runtime could not read its end, whatever the lines before that said.
     */
    private static final Set<String> UNCERTAIN_CAUSES =
            Set.of("PUSH_TRANSPORT_FAILED", "PUSH_FAILED", "PUBLISHER_FAILED", "PUBLICATION_UNKNOWN");

    private boolean hasPush;

    private boolean hasDenial;

    private boolean isUncertain;

    void accept(JsonNode line) {
        switch (line.path("event").asText("")) {
            case "pushed" -> hasPush = true;
            case "nothing_to_publish" -> hasDenial = true;
            case "failed" -> failed(line);
            default -> {
            }
        }
    }

    /** {@code pushedBefore} is missing in the lines of an older publisher and in the ones a runtime writes in its place. */
    private void failed(JsonNode line) {
        String cause = line.path("cause").asText("PUBLISHER_FAILED");
        JsonNode pushedBefore = line.path("pushedBefore");
        hasPush |= pushedBefore.asBoolean(false);
        isUncertain |= UNCERTAIN_CAUSES.contains(cause);
        hasDenial |= pushedBefore.isBoolean() && !pushedBefore.asBoolean() && !BUNDLE_UNREADABLE.equals(cause);
    }

    /** Whether a commit of the run reached the forge, or null when the lines do not settle it. */
    Boolean pushed() {
        if (hasPush) {
            return true;
        }
        return hasDenial && !isUncertain ? Boolean.FALSE : null;
    }
}
