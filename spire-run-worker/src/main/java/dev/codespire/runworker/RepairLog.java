package dev.codespire.runworker;

/** First terminal line wins. Older writers did not say whether they checked the destination. */
record RepairLog(PublisherOutcome outcome) {
    void accept(String line) {
        if (!outcome.publicationReported()) outcome.accept(line);
    }

    String cause() {
        String cause = outcome.failureCause().orElse("PUBLISHER_FAILED");
        if (outcome.unchanged()) return cause;
        return switch (cause) {
            case "PUSH_REJECTED" -> "REFUSAL_UNRESOLVED";
            case "PUSH_TRANSPORT_FAILED", "PUSH_FAILED" -> "TRANSPORT_UNRESOLVED";
            case "NON_FAST_FORWARD" -> "MOVEMENT_UNRESOLVED";
            default -> cause;
        };
    }
}
