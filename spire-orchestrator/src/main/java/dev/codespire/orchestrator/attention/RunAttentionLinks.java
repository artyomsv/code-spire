package dev.codespire.orchestrator.attention;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** The addresses a bell row about a run gives the dashboard, which calls them as they are. */
public final class RunAttentionLinks {

    private RunAttentionLinks() {
    }

    /** The run id is one path segment. A fix run's id holds the forge's own thread reference, so it may hold any character. */
    public static String dismiss(String runId) {
        return "/api/runs/" + URLEncoder.encode(runId, StandardCharsets.UTF_8).replace("+", "%20") + "/attention-ack";
    }
}
