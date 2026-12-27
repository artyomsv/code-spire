package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.scm.RepoRef;

import java.time.Duration;

/**
 * One pull request, {@code GET /pulls/{n}}: only an answer about the very number that was asked for counts, because a
 * review is ended and a pull request is merged on it.
 */
final class GitHubOnePullRequest {

    static final Duration LIMIT = Duration.ofSeconds(30);

    private final GitHubClient client;

    GitHubOnePullRequest(GitHubClient client) {
        this.client = client;
    }

    JsonNode read(RepoRef repo, long number) {
        return numbered(client.getIdentityJson(path(repo, number)), repo, number);
    }

    /** {@link #read} for a caller that acts on how the pull request ended: an answer that does not say it fails. */
    JsonNode readWithPhase(RepoRef repo, long number) {
        JsonNode pull = read(repo, number);
        if (phaseIn(pull) == PullRequestPhase.UNKNOWN) {
            throw new IllegalStateException("GitHub's answer does not say whether " + repo.full() + "#" + number
                    + " is open, closed or merged");
        }
        return pull;
    }

    /**
     * One request: neither the checks nor the base branch is read.
     *
     * @param limit for the whole call, its body included: a stalled one must not hold the hourly check
     */
    PullRequestPhase phaseOf(RepoRef repo, long number, Duration limit) {
        return phaseIn(numbered(client.getJsonWithin(path(repo, number), limit), repo, number));
    }

    /** An answer that does not say "merged" is not known: a merge cannot be told from a close. */
    static PullRequestPhase phaseIn(JsonNode pull) {
        JsonNode merged = pull.path("merged");
        return merged.isBoolean() ? PullRequestPhase.of(pull.path("state").asText(""), merged.asBoolean())
                : PullRequestPhase.UNKNOWN;
    }

    /** The pull request's number, or 0 when the answer has no whole positive one: a text or a fraction is no number. */
    static long numberOf(JsonNode pull) {
        JsonNode number = pull.path("number");
        return number.isIntegralNumber() && number.canConvertToLong() ? Math.max(0, number.asLong()) : 0;
    }

    /** The message has no text of the answer: callers log it. */
    private static JsonNode numbered(JsonNode pull, RepoRef repo, long asked) {
        long answered = numberOf(pull);
        if (answered != asked) {
            throw new IllegalStateException("GitHub answered " + (answered == 0 ? "no valid number"
                    : "pull request " + answered) + " for " + repo.full() + "#" + asked);
        }
        return pull;
    }

    private static String path(RepoRef repo, long number) {
        if (number < 1) throw new IllegalArgumentException("A pull request number is required");
        return "/repos/" + repo.full() + "/pulls/" + number;
    }
}
