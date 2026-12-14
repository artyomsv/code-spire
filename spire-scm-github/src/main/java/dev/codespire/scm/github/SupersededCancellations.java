package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Drops a cancelled check run when a newer run of the same check exists, whoever cancelled it. {@code filter=latest}
 * is the newest run per check <em>suite</em>: when a newer workflow run cancels an older one on the same commit (a {@code concurrency} group), the
 * older suite's cancelled runs stay in the list beside the newer suite's results, and would read as red for ever
 * (stukans/monorepo#1912, 2026-12-11).
 *
 * <p>A check is one workflow's job name for GitHub Actions, and one app's run name for any other app. An Actions run is
 * named after its job alone, so two workflows with a {@code build} job are two checks: the workflow comes from the
 * suite's workflow run ({@code GET /actions/runs?head_sha=}). An Actions run whose workflow is not known is never
 * dropped and never replaces another. Only a cancelled run is dropped, and only when a newer run (a higher id: an id
 * grows with its creation) of the same check exists; any other older run, a failure included, still counts. A run
 * whose id or app GitHub did not name belongs to no known check, so it replaces nothing and nothing replaces it.
 */
final class SupersededCancellations {
    private static final String CANCELLED = "cancelled";
    private static final String ACTIONS_APP = "github-actions";

    private SupersededCancellations() {}

    /** Whether any run could be dropped, so the workflow read is needed at all. */
    static boolean anyCancelled(List<JsonNode> checkRuns) {
        return checkRuns.stream().anyMatch(run -> CANCELLED.equals(run.path("conclusion").asText("")));
    }

    /** {@code checkRuns} without the superseded cancellations, in input order. */
    static List<JsonNode> drop(List<JsonNode> checkRuns, Map<Long, Long> workflowOfSuite) {
        Map<String, Long> newestIds = new HashMap<>();
        for (JsonNode run : checkRuns) {
            String check = checkOf(run, workflowOfSuite);
            if (check != null) newestIds.merge(check, run.path("id").asLong(), Math::max);
        }
        return checkRuns.stream().filter(run -> !superseded(run, workflowOfSuite, newestIds)).toList();
    }

    private static boolean superseded(JsonNode run, Map<Long, Long> workflowOfSuite, Map<String, Long> newestIds) {
        if (!CANCELLED.equals(run.path("conclusion").asText(""))) return false;
        String check = checkOf(run, workflowOfSuite);
        return check != null && run.path("id").asLong() < newestIds.get(check);
    }

    /** The check a run belongs to, or null when the run, its app or an Actions run's workflow is not known. */
    private static String checkOf(JsonNode run, Map<Long, Long> workflowOfSuite) {
        String name = run.path("name").asText("");
        String app = run.path("app").path("slug").asText("");
        long appId = run.path("app").path("id").asLong();
        if (run.path("id").asLong() <= 0 || appId <= 0 || app.isEmpty()) return null;
        if (!ACTIONS_APP.equals(app)) return "app/" + appId + "/" + name;
        Long workflow = workflowOfSuite.get(run.path("check_suite").path("id").asLong());
        return workflow == null ? null : "workflow/" + workflow + "/" + name;
    }
}
