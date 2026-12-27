package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One read of a head commit's checks: its commit statuses and every page of its check runs, without a cancelled run
 * that a newer run of the same check replaced ({@link SupersededCancellations}, which reads the head's workflow runs
 * only when a run was cancelled). The land path counts these; the review wait counts {@link GitHubRollupChecks}, and
 * these only when GitHub refuses that query.
 */
final class GitHubHeadChecks {

    /** Mirrors the approval source: a full last page at the cap cannot prove the history complete. */
    static final int CHECK_RUN_PAGES = 10;
    private static final int PAGE_SIZE = 100;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");

    /** The head's statuses and kept runs; {@code complete} is false when either list could not be read to its end. */
    record Read(String head, JsonNode statuses, List<JsonNode> runs, boolean complete) {
    }

    /** The check runs as GitHub listed them; {@code complete} is false when the last page asked for was full. */
    private record Runs(List<JsonNode> rows, boolean complete) {
    }

    private GitHubHeadChecks() {
    }

    static Read read(GitHubClient client, RepoRef repo, String headSha) {
        if (!SHA.matcher(headSha).matches()) throw new IllegalStateException("Pull request head carried no sha");
        String commit = repoPath(repo) + "/commits/" + headSha;
        JsonNode combined = client.getIdentityJson(commit + "/status?per_page=" + PAGE_SIZE);
        JsonNode statuses = combined.path("statuses");
        if (!statuses.isArray()) throw new IllegalStateException("Commit statuses could not be read for " + headSha);
        boolean complete = combined.path("total_count").asInt(0) <= statuses.size();
        Runs runs = runs(client, commit);
        Map<Long, SupersededCancellations.WorkflowRun> workflows = SupersededCancellations.anyCancelled(runs.rows())
                ? workflowsOf(client, repo, headSha) : Map.of();
        return new Read(headSha, statuses, SupersededCancellations.drop(runs.rows(), workflows), complete && runs.complete());
    }

    /**
     * Every page of the head's check runs. The pages are offsets, so a check that starts or ends between two of them
     * moves the rows: one run comes twice, or one is never sent. Either fails the read, which its caller repeats; the
     * lost run could be the red one.
     */
    private static Runs runs(GitHubClient client, String commit) {
        List<JsonNode> runs = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        int reported = 0;
        for (int page = 1; page <= CHECK_RUN_PAGES; page++) {
            // The latest attempt of each check only: a job that failed and passed on a re-run counts once, as passed.
            // GitHub's default is the same today; naming it keeps a changed default from reading an old failure.
            JsonNode body = client.getIdentityJson(commit + "/check-runs?filter=latest&per_page=" + PAGE_SIZE
                    + "&page=" + page);
            JsonNode rows = body.path("check_runs");
            if (!rows.isArray()) throw new IllegalStateException("Check runs could not be read at " + commit);
            for (JsonNode run : rows) {
                if (run.path("id").isIntegralNumber() && !ids.add(run.path("id").asLong()))
                    throw new IllegalStateException("GitHub's check runs sent one run twice");
                runs.add(run);
            }
            reported = Math.max(reported, body.path("total_count").asInt(0));
            if (rows.size() < PAGE_SIZE) {
                if (reported > runs.size())
                    throw new IllegalStateException("GitHub reports " + reported + " check runs and sent " + runs.size());
                return new Runs(runs, true);
            }
        }
        return new Runs(runs, false);
    }

    /**
     * The workflow run of each Actions check suite on the head: {@code GET /actions/runs?head_sha=}, one page. A lasting
     * refusal (no {@code actions: read}) knows no workflow, so no Actions run is dropped and a cancelled one stays red,
     * as before; a suite past the first page is the same. Any other failure fails the read.
     */
    static Map<Long, SupersededCancellations.WorkflowRun> workflowsOf(GitHubClient client, RepoRef repo,
                                                                      String headSha) {
        JsonNode rows;
        try {
            String path = repoPath(repo) + "/actions/runs?head_sha=" + headSha + "&per_page=" + PAGE_SIZE;
            rows = client.getIdentityJson(path).path("workflow_runs");
        } catch (GitHubApiException failure) {
            // Only a lasting refusal reads as no workflow; a fault or a rate limit fails the whole read, which the
            // caller retries, rather than turning a green head red for one bad answer.
            if (lastingRefusal(failure)) return Map.of();
            throw failure;
        }
        if (!rows.isArray()) throw new IllegalStateException("Workflow runs could not be read for " + headSha);
        Map<Long, SupersededCancellations.WorkflowRun> workflows = new HashMap<>();
        for (JsonNode row : rows) {
            if (row.path("check_suite_id").isIntegralNumber() && row.path("workflow_id").isIntegralNumber()) {
                workflows.put(row.path("check_suite_id").asLong(), new SupersededCancellations.WorkflowRun(
                        row.path("id").asLong(), row.path("workflow_id").asLong(), row.path("status").asText(""),
                        row.path("conclusion").asText("")));
            }
        }
        return workflows;
    }

    /** No permission for the read (403 that is not a rate limit), or nothing there (404). */
    static boolean lastingRefusal(GitHubApiException failure) {
        return failure.status() == 404 || (failure.status() == 403 && !failure.isRateLimited());
    }

    static String repoPath(RepoRef repo) {
        return "/repos/" + repo.full();
    }
}
