package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestLander.CheckRerun;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.RerunAnswer;
import dev.codespire.contract.port.PullRequestLander.RerunState;
import dev.codespire.contract.scm.RepoRef;

import java.io.UncheckedIOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs the failed Actions jobs of a head again (artyomsv/code-spire#788). GitHub does that for a whole workflow run that has
 * ended: {@code POST /actions/runs/{id}/rerun-failed-jobs}, which needs {@code actions: write}. Only a job that failed or ran
 * out of time counts: a cancelled one can be a person's decision.
 */
final class GitHubCheckRerun {
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,19}");
    private static final Set<String> CAN_PASS_LATER = Set.of("failure", "timed_out");
    /** A run in one of these goes on by itself. One that waits for a person's approval ("waiting") does not. */
    private static final Set<String> GOES_ON = Set.of("queued", "in_progress", "requested", "pending");
    private static final String ENDED = "completed";
    private final GitHubClient client;
    private final String base;

    GitHubCheckRerun(GitHubClient client, RepoRef repo) {
        this.client = client;
        this.base = "/repos/" + repo.full() + "/actions/";
    }

    CheckRerun of(String head, List<FailedCheck> failed) {
        Set<String> runs = new LinkedHashSet<>();
        for (FailedCheck check : failed) {
            if (check.logRef() == null || !ID.matcher(check.logRef()).matches() || !CAN_PASS_LATER.contains(check.conclusion())) {
                return CheckRerun.IMPOSSIBLE;
            }
            JsonNode job = found("jobs/" + check.logRef());
            String run = job == null ? "" : job.path("run_id").asText("");
            if (!ID.matcher(run).matches() || !head.equals(job.path("head_sha").asText(""))) return CheckRerun.IMPOSSIBLE;
            runs.add(run);
        }
        return runs.isEmpty() ? CheckRerun.IMPOSSIBLE : ended(runs);
    }

    private CheckRerun ended(Set<String> runs) {
        boolean running = false;
        for (String id : runs) {
            JsonNode run = found("runs/" + id);
            String status = run == null ? "" : run.path("status").asText("");
            if (!ENDED.equals(status) && !GOES_ON.contains(status)) return CheckRerun.IMPOSSIBLE;
            running |= !ENDED.equals(status);
        }
        return running ? new CheckRerun(RerunState.NOT_YET, List.of()) : new CheckRerun(RerunState.POSSIBLE, List.copyOf(runs));
    }

    /** Null when GitHub does not show it to this account, or it is gone. */
    private JsonNode found(String path) {
        try {
            return client.getIdentityJson(base + path);
        } catch (GitHubApiException failure) {
            if (GitHubHeadChecks.lastingRefusal(failure)) return null;
            throw failure;
        }
    }

    RerunAnswer start(List<String> runs) {
        RerunAnswer answer = RerunAnswer.REFUSED;
        for (String run : runs) {
            RerunAnswer one = start(run);
            if (one == RerunAnswer.STARTED || answer == RerunAnswer.REFUSED) answer = one;
        }
        return answer;
    }

    private RerunAnswer start(String run) {
        if (!ID.matcher(run).matches()) return RerunAnswer.REFUSED;
        try {
            client.postJson(base + "runs/" + run + "/rerun-failed-jobs", Map.of());
            return RerunAnswer.STARTED;
        } catch (GitHubApiException failure) {
            return GitHubHeadChecks.lastingRefusal(failure) ? RerunAnswer.REFUSED : RerunAnswer.FAILED;
        } catch (UncheckedIOException lost) {
            return RerunAnswer.FAILED;
        }
    }
}
