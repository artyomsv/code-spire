package dev.codespire.runworker;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.event.PushFailure;

/** Keep only recognized failure categories and explicit branch evidence from the publisher. */
record PublisherFailureReport(String cause, String detail, boolean unchanged) {
    static PublisherFailureReport parse(JsonNode node) {
        String cause = node.path("cause").asText("");
        String failureCause = switch (cause) {
            case "REFUSAL_UNRESOLVED", "MOVEMENT_UNRESOLVED", "TRANSPORT_UNRESOLVED", "REMOTE_HEAD_UNCHANGED",
                    "PUSH_REJECTED", "PUSH_TRANSPORT_FAILED", "PUSH_FAILED", "NON_FAST_FORWARD", "REMOTE_HEAD_MOVED",
                    "PUBLICATION_CANCELLED", "PUBLICATION_PERMIT_EXPIRED", "PERMITTED_HEAD_UNAVAILABLE",
                    "BASE_TIP_UNAVAILABLE", "BUNDLE_UNREADABLE", "START_NOT_DESCENDED", "PUBLISHER_MISCONFIGURED",
                    "STORE_UNAVAILABLE", "PUBLISHER_NOT_READY", "PUBLICATION_UNKNOWN", "MERGE_UNRESOLVED",
                    "HANDOFF_LOST", "CHECKPOINT_MISSING", "CLONE_FAILED", "VERIFY_PREPARE_FAILED" -> cause;
            default -> "PUBLISHER_FAILED";
        };
        boolean unchanged = node.path("unchanged").isBoolean() && node.path("unchanged").booleanValue();
        String failureDetail = switch (failureCause) {
            case "REFUSAL_UNRESOLVED", "PUSH_REJECTED" -> PushFailure.category(node.path("detail").asText(""));
            default -> PushFailure.detail(failureCause, failureCause);
        };
        return new PublisherFailureReport(failureCause, failureDetail, unchanged);
    }
}
