package dev.codespire.orchestrator.work;

import java.util.regex.Pattern;

/**
 * What a log or a screen may show of a run worker's status. The status comes from the bus, so any text can be in it: only
 * a value of the form that a run worker writes is shown.
 */
final class WorkerStatusText {

    static final String NO_ID = "(not a worker id)";

    static final String NO_ARM = "unknown";

    /** {@code UUID.toString}, which is how a run worker names itself. */
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /**
     * The form of a {@code RuntimeType} name. This service names no runtime, so it knows the form only. No digits, no lower
     * case and a short limit: an address, a token or a sentence does not fit.
     */
    private static final Pattern ARM = Pattern.compile("[A-Z][A-Z_]{1,19}");

    private WorkerStatusText() {
    }

    static String id(String workerId) {
        return workerId != null && ID.matcher(workerId).matches() ? workerId : NO_ID;
    }

    static String arm(String arm) {
        return arm != null && ARM.matcher(arm).matches() ? arm : NO_ARM;
    }
}
