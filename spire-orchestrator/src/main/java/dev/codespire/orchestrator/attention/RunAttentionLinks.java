package dev.codespire.orchestrator.attention;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** The addresses a bell row about a run gives the dashboard, which calls them as they are. */
public final class RunAttentionLinks {

    private RunAttentionLinks() {
    }

    /** Dismisses the refused push of a run. */
    static String dismissRefusedPush(String runId) {
        return ofRun(runId, "attention-ack");
    }

    /** Dismisses the row of a run past the slot limit, and nothing else about it. */
    public static String dismissSlotLimit(String runId) {
        return ofRun(runId, "slot-limit-ack");
    }

    /** The run id is one path segment. A fix run's id holds the forge's own thread reference, so it may hold any character. */
    private static String ofRun(String runId, String action) {
        return "/api/runs/" + URLEncoder.encode(runId, StandardCharsets.UTF_8).replace("+", "%20") + "/" + action;
    }
}
