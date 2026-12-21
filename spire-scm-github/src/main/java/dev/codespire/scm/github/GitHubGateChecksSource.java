package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * GitHub's read adapter for a decision to repair failed checks. It lists the same results the review gate counts
 * ({@link GitHubHeadChecks}): every run is its own entry, so a job of one workflow never hides a job with the same name
 * in another, and only a cancelled run that a newer run of the same check replaced is left out. A list that is not
 * complete, or an entry whose state GitHub did not say, fails the read. The review's context read
 * ({@link GitHubCiReads}) shortens and fills in instead, which is right for text a model reads and wrong for a decision.
 */
final class GitHubGateChecksSource extends GitHubDiffSource {
    private static final String COMPLETED = "completed";
    private static final Set<String> STATUS_STATES = Set.of("error", "failure", "pending", "success");

    private final GitHubClient client;

    GitHubGateChecksSource(GitHubClient client) {
        super(client);
        this.client = client;
    }

    @Override
    public DiffSource requiringCompleteChecks() {
        return this;
    }

    @Override
    public List<CheckRun> fetchCheckRuns(RepoRef repo, String commit) {
        GitHubHeadChecks.Runs read = GitHubHeadChecks.runs(client, repo, commit);
        if (!read.complete() || !read.counted()) throw new IllegalStateException("Incomplete check runs");
        return read.rows().stream()
                .map(run -> new CheckRun(required(run, "name"), result(run), GitHubCiReads.logRef(run))).toList();
    }

    @Override
    public List<CheckRun> fetchCommitStatuses(RepoRef repo, String commit) {
        GitHubHeadChecks.Statuses read = GitHubHeadChecks.statuses(client, repo, commit);
        if (!read.complete()) throw new IllegalStateException("Incomplete commit statuses");
        List<CheckRun> statuses = new ArrayList<>();
        for (JsonNode status : read.rows()) {
            String state = required(status, "state");
            if (!STATUS_STATES.contains(state)) throw new IllegalStateException("Unknown commit status state");
            statuses.add(new CheckRun(required(status, "context"), state, null));
        }
        return statuses;
    }

    /** A finished run's conclusion, or the status of one that has not finished. */
    private static String result(JsonNode run) {
        String status = required(run, "status");
        return COMPLETED.equals(status) ? required(run, "conclusion") : status;
    }

    private static String required(JsonNode entry, String field) {
        JsonNode value = entry.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException("A check carried no usable " + field);
        }
        return value.asText();
    }
}
