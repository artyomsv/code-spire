package dev.codespire.contract.event;

/** Only closed categories cross the publication boundary, including from older publishers. */
public final class PushFailure {
    private PushFailure() {}

    public static String category(String value) {
        return switch (value) {
            case "INTERNAL", "POLICY", "ACCESS" -> value;
            case null, default -> "UNKNOWN";
        };
    }

    public static String detail(String cause, String value) {
        return switch (RunFailureCause.of(cause)) {
            case PUSH_REJECTED -> category(value);
            case PUSH_TRANSPORT_FAILED -> "The forge connection failed";
            case NON_FAST_FORWARD -> "The destination changed or disappeared";
            default -> value;
        };
    }
}
