package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the check runs of a head without what a newer workflow run replaced.
 *
 * <p>Drops a cancelled check run when a newer run of the same check exists, whoever cancelled it. {@code filter=latest}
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
 *
 * <p>One failure is a cancellation too: a job that runs {@code if: always()} to sum up the others fails when its whole
 * workflow run was cancelled (artyomsv/code-spire#546, 2026-12-14). So a failure inside a cancelled workflow run is read
 * as a cancelled run. Such a job starts last, so its newer run may not exist for many minutes: while a newer run of the
 * workflow still works, the old result is read as a check that still runs.
 */
final class SupersededCancellations {
    private static final String CANCELLED = "cancelled";
    private static final String FAILURE = "failure";
    private static final String COMPLETED = "completed";
    private static final String IN_PROGRESS = "in_progress";
    private static final String ACTIONS_APP = "github-actions";

    /** A workflow run of the head: its own id, its workflow, and the status and conclusion GitHub gives it. */
    record WorkflowRun(long id, long workflow, String status, String conclusion) {

        private boolean isCancelled() {
            return CANCELLED.equals(conclusion);
        }

        /** An unnamed status is not taken for a running one. */
        private boolean isRunning() {
            return !status.isEmpty() && !COMPLETED.equals(status);
        }
    }

    private SupersededCancellations() {}

    /** Whether any run could be dropped, so the workflow read is needed at all. */
    static boolean anyCancelled(List<JsonNode> checkRuns) {
        return checkRuns.stream().anyMatch(run -> CANCELLED.equals(run.path("conclusion").asText("")));
    }

    /** {@code checkRuns} without the superseded cancellations, in input order; one still awaited reads as running. */
    static List<JsonNode> drop(List<JsonNode> checkRuns, Map<Long, WorkflowRun> workflowOfSuite) {
        Map<String, Long> newestIds = new HashMap<>();
        for (JsonNode run : checkRuns) {
            String check = checkOf(run, workflowOfSuite);
            if (check != null) newestIds.merge(check, run.path("id").asLong(), Math::max);
        }
        return checkRuns.stream().filter(run -> !superseded(run, workflowOfSuite, newestIds))
                .map(run -> awaitsItsReplacement(run, workflowOfSuite) ? stillRunning(run) : run).toList();
    }

    private static boolean superseded(JsonNode run, Map<Long, WorkflowRun> workflowOfSuite,
                                      Map<String, Long> newestIds) {
        if (!CANCELLED.equals(run.path("conclusion").asText("")) && !failedByCancellation(run, workflowOfSuite)) {
            return false;
        }
        String check = checkOf(run, workflowOfSuite);
        return check != null && run.path("id").asLong() < newestIds.get(check);
    }

    private static boolean failedByCancellation(JsonNode run, Map<Long, WorkflowRun> workflowOfSuite) {
        WorkflowRun workflow = workflowOf(run, workflowOfSuite);
        return workflow != null && workflow.isCancelled() && FAILURE.equals(run.path("conclusion").asText(""));
    }

    /** A cancelled workflow run's job, whose newer run the newest workflow run has still to start. */
    private static boolean awaitsItsReplacement(JsonNode run, Map<Long, WorkflowRun> workflowOfSuite) {
        WorkflowRun own = workflowOf(run, workflowOfSuite);
        if (own == null || !own.isCancelled()) return false;
        String conclusion = run.path("conclusion").asText("");
        if (!CANCELLED.equals(conclusion) && !FAILURE.equals(conclusion)) return false;
        return workflowOfSuite.values().stream().filter(other -> other.workflow() == own.workflow())
                .max(Comparator.comparingLong(WorkflowRun::id))
                .filter(newest -> newest.id() > own.id() && newest.isRunning()).isPresent();
    }

    private static JsonNode stillRunning(JsonNode run) {
        ObjectNode running = run.deepCopy();
        running.remove("conclusion");
        return running.put("status", IN_PROGRESS);
    }

    /** The workflow run of a GitHub Actions check run, or null for another app's run and for one not known. */
    private static WorkflowRun workflowOf(JsonNode run, Map<Long, WorkflowRun> workflowOfSuite) {
        if (!ACTIONS_APP.equals(run.path("app").path("slug").asText(""))) return null;
        return workflowOfSuite.get(run.path("check_suite").path("id").asLong());
    }

    /** The check a run belongs to, or null when the run, its app or an Actions run's workflow is not known. */
    private static String checkOf(JsonNode run, Map<Long, WorkflowRun> workflowOfSuite) {
        String name = run.path("name").asText("");
        String app = run.path("app").path("slug").asText("");
        long appId = run.path("app").path("id").asLong();
        if (run.path("id").asLong() <= 0 || appId <= 0 || app.isEmpty()) return null;
        if (!ACTIONS_APP.equals(app)) return "app/" + appId + "/" + name;
        WorkflowRun workflow = workflowOf(run, workflowOfSuite);
        return workflow == null ? null : "workflow/" + workflow.workflow() + "/" + name;
    }
}
