package dev.codespire.orchestrator.work;

import java.util.Set;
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

    /** The names of {@code RuntimeType}, which this service does not have. A new one is shown as unknown until it is here. */
    private static final Set<String> ARMS = Set.of("DOCKER", "KUBERNETES");

    private WorkerStatusText() {
    }

    static String id(String workerId) {
        return workerId != null && ID.matcher(workerId).matches() ? workerId : NO_ID;
    }

    static String arm(String arm) {
        return arm != null && ARMS.contains(arm) ? arm : NO_ARM;
    }
}
