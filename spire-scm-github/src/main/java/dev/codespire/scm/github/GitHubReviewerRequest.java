package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestSink;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Asks GitHub to request reviewers, and reads whether it did (ADR-047 D9).
 *
 * <p>The status alone does not say it. For a login that GitHub does not know it answers 201 and leaves the login out of
 * {@code requested_reviewers}. A login that may not review gets a 422.
 */
final class GitHubReviewerRequest {

    private static final int CREATED = 201;
    private static final int UNPROCESSABLE = 422;

    private final GitHubClient client;

    GitHubReviewerRequest(GitHubClient client) {
        this.client = client;
    }

    void send(String path, List<String> logins) {
        JsonNode requested = ask(path, logins).path("requested_reviewers");
        // Nobody knows what such an answer means, so it is a fault: neither a success nor a refusal of the login.
        if (!requested.isArray()) {
            throw new GitHubApiException(CREATED, "POST", path, "response carried no list of requested reviewers");
        }
        for (String login : logins) {
            if (!lists(requested, login)) throw new PullRequestSink.DeliveryUnavailable("reviewer_not_added");
        }
    }

    private JsonNode ask(String path, List<String> logins) {
        try {
            return client.postJson(path, Map.of("reviewers", logins));
        } catch (GitHubApiException e) {
            if (e.status() == UNPROCESSABLE) {
                throw new PullRequestSink.DeliveryUnavailable(
                        isAboutCollaborators(e) ? "reviewer_not_collaborator" : "reviewer_request_unprocessable");
            }
            throw e;
        }
    }

    /** GitHub keeps a login as its owner wrote it and compares it without case. */
    private static boolean lists(JsonNode requested, String login) {
        for (JsonNode reviewer : requested) {
            if (login.equalsIgnoreCase(reviewer.path("login").asText(""))) return true;
        }
        return false;
    }

    /** GitHub's 422 for a login outside the repository says "collaborators"; any other 422 keeps a name of its own (M-6). */
    private static boolean isAboutCollaborators(GitHubApiException e) {
        return e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("collaborator");
    }
}
