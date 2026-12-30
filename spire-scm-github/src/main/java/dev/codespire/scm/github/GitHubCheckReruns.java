package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.RepoRef;

import java.io.UncheckedIOException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs the failed Actions jobs of a head again. GitHub does that for a whole workflow run that has ended:
 * {@code POST /actions/runs/{id}/rerun-failed-jobs}, which needs {@code actions: write}. Only a job that failed or ran out of
 * time counts, in a run that ended the same way: a cancelled one can be a person's decision.
 */
final class GitHubCheckReruns implements CheckReruns {
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,19}");
    private static final Set<String> CAN_PASS_LATER = Set.of("failure", "timed_out");
    /** A run in one of these goes on by itself. One that waits for a person's approval ("waiting") does not. */
    private static final Set<String> GOES_ON = Set.of("queued", "in_progress", "requested", "pending");
    private static final String ENDED = "completed";
    private final GitHubClient client;

    GitHubCheckReruns(GitHubClient client) {
        this.client = client;
    }

    @Override
    public Possible possible(RepoRef repo, String head, List<FailedCheck> failed) {
        // A list this long may be cut, and what is not in it can be a check that must not run again.
        if (failed.isEmpty() || failed.size() >= PullRequestLander.MAX_FAILED_CHECKS
                || !failed.stream().allMatch(GitHubCheckReruns::mayRunAgain)) return Possible.not(State.IMPOSSIBLE);
        try {
            return ofRuns(repo, head, failed);
        } catch (GitHubApiException failure) {
            if (failure.isNotFound()) return Possible.not(State.IMPOSSIBLE);
            if (failure.isLastingRefusal()) return Possible.not(State.REFUSED);
            throw failure;
        }
    }

    @Override
    public Settlement settlement(RepoRef repo, Observation observation) {
        String head = observation.head();
        Map<String, JsonNode> runs = new LinkedHashMap<>();
        try {
            for (String id : observation.runIds()) {
                if (!ID.matcher(id).matches()) return Settlement.REFUSED;
                JsonNode run = client.getIdentityJson(actions(repo) + "runs/" + id);
                Settlement state = status(run, head);
                if (state != Settlement.SETTLED) return state;
                runs.put(id, run);
            }
            // A new attempt can finish before the check list replaces the old job.
            for (FailedCheck check : observation.failed()) {
                if (check.logRef() == null || !ID.matcher(check.logRef()).matches()) continue;
                JsonNode job = client.getIdentityJson(actions(repo) + "jobs/" + check.logRef());
                if (GOES_ON.contains(job.path("status").asText())) return Settlement.PENDING;
                String id = job.path("run_id").asText("");
                if (!ID.matcher(id).matches() || !head.equals(job.path("head_sha").asText())) return Settlement.PENDING;
                JsonNode run = runs.computeIfAbsent(id, key -> client.getIdentityJson(actions(repo) + "runs/" + key));
                Settlement state = status(run, head);
                if (state != Settlement.SETTLED) return state;
                if (attemptOf(job) != attemptOf(run)) return Settlement.PENDING;
            }
            return Settlement.SETTLED;
        } catch (GitHubApiException failure) {
            return failure.isLastingRefusal() ? Settlement.REFUSED : Settlement.PENDING;
        } catch (UncheckedIOException unavailable) {
            return Settlement.PENDING;
        }
    }

    private static Settlement status(JsonNode run, String head) {
        String status = run.path("status").asText();
        if (GOES_ON.contains(status)) return Settlement.PENDING;
        if (!ENDED.equals(status)) return Settlement.REFUSED;
        return attemptOf(run) > 0 && head.equals(run.path("head_sha").asText(head))
                ? Settlement.SETTLED : Settlement.PENDING;
    }

    private static boolean mayRunAgain(FailedCheck check) {
        return check.logRef() != null && ID.matcher(check.logRef()).matches() && CAN_PASS_LATER.contains(check.conclusion());
    }

    private Possible ofRuns(RepoRef repo, String head, List<FailedCheck> failed) {
        Map<String, State> runs = new LinkedHashMap<>();
        Map<String, JsonNode> read = new LinkedHashMap<>();
        for (FailedCheck check : failed) {
            JsonNode job = client.getIdentityJson(actions(repo) + "jobs/" + check.logRef());
            String id = job.path("run_id").asText("");
            if (!ID.matcher(id).matches() || !head.equals(job.path("head_sha").asText(""))) return Possible.not(State.IMPOSSIBLE);
            JsonNode run = read.computeIfAbsent(id, wanted -> client.getIdentityJson(actions(repo) + "runs/" + wanted));
            runs.merge(id, stateOf(run, job), GitHubCheckReruns::worse);
        }
        State state = runs.values().stream().reduce(State.POSSIBLE, GitHubCheckReruns::worse);
        if (state == State.POSSIBLE && !runs.keySet().stream().allMatch(id -> nothingCancelled(repo, id))) return Possible.not(State.IMPOSSIBLE);
        return new Possible(state, state != State.POSSIBLE ? List.of()
                : runs.keySet().stream().map(id -> new Run(id, attemptOf(read.get(id)))).toList());
    }

    /** The request starts each failed job of the run and what depends on it, also one that the review gate does not count. */
    private boolean nothingCancelled(RepoRef repo, String run) {
        JsonNode page = client.getIdentityJson(actions(repo) + "runs/" + run + "/jobs?filter=latest&per_page=100");
        JsonNode jobs = page.path("jobs");
        if (!jobs.isArray() || jobs.isEmpty() || jobs.size() != page.path("total_count").asInt()) return false;
        for (JsonNode job : jobs) {
            if ("cancelled".equals(job.path("conclusion").asText(""))) return false;
        }
        return true;
    }

    private static State worse(State one, State other) {
        return one.ordinal() > other.ordinal() ? one : other;
    }

    /** The job must be one of the run's newest attempt: an older one says nothing about what would run again now. */
    private static State stateOf(JsonNode run, JsonNode job) {
        String status = run.path("status").asText("");
        if (GOES_ON.contains(status)) return State.NOT_YET;
        return attemptOf(job) > 0 && failedAt(run, attemptOf(job)) ? State.POSSIBLE : State.IMPOSSIBLE;
    }

    private static int attemptOf(JsonNode runOrJob) {
        return runOrJob.path("run_attempt").asInt(0);
    }

    private static boolean failedAt(JsonNode run, int attempt) {
        return ENDED.equals(run.path("status").asText("")) && CAN_PASS_LATER.contains(run.path("conclusion").asText(""))
                && attemptOf(run) == attempt;
    }

    @Override
    public Answer start(RepoRef repo, List<Run> runs) {
        Set<Answer> answers = EnumSet.noneOf(Answer.class);
        for (Run run : runs) answers.add(start(repo, run));
        if (answers.isEmpty() || answers.equals(EnumSet.of(Answer.REFUSED))) return Answer.REFUSED;
        if (answers.contains(Answer.REFUSED)) return Answer.PARTLY_REFUSED;
        return answers.contains(Answer.STARTED) ? Answer.STARTED : Answer.FAILED;
    }

    private Answer start(RepoRef repo, Run run) {
        if (!ID.matcher(run.id()).matches()) return Answer.REFUSED;
        String path = actions(repo) + "runs/" + run.id();
        try {
            if (!failedAt(client.getIdentityJson(path), run.attempt())) return Answer.FAILED;
            client.postJson(path + "/rerun-failed-jobs", Map.of());
            return Answer.STARTED;
        } catch (GitHubApiException failure) {
            return failure.isLastingRefusal() ? Answer.REFUSED : Answer.FAILED;
        } catch (UncheckedIOException lost) {
            return Answer.FAILED;
        }
    }

    private static String actions(RepoRef repo) {
        return "/repos/" + repo.full() + "/actions/";
    }
}
