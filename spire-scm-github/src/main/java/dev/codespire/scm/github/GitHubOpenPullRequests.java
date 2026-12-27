package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestLander.OpenPullRequests;
import dev.codespire.contract.scm.RepoRef;

import java.util.HashSet;
import java.util.Set;

/**
 * The numbers of a repository's open pull requests, {@code GET /pulls?state=open}, page by page
 * (artyomsv/code-spire#777). A full last page at {@value #MAX_PAGES} pages is a list cut short, which says nothing
 * about any pull request; a page that fails, or that is not a list of numbered pull requests, fails the read.
 *
 * <p>The oldest come first, so one opened while the pages are read is added at the end. One closed meanwhile still moves
 * the later ones a place forward, and one of them can be missed: the caller reads a missing one alone.
 */
final class GitHubOpenPullRequests {

    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 30;

    private final GitHubClient client;

    GitHubOpenPullRequests(GitHubClient client) {
        this.client = client;
    }

    OpenPullRequests read(RepoRef repo) {
        String path = "/repos/" + repo.full() + "/pulls?state=open&sort=created&direction=asc&per_page=" + PAGE_SIZE
                + "&page=";
        Set<Long> numbers = new HashSet<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode pulls = client.getIdentityJson(path + page);
            if (!pulls.isArray()) throw unreadable(repo);
            for (JsonNode pull : pulls) {
                numbers.add(numberOf(pull, repo));
            }
            if (pulls.size() < PAGE_SIZE) return OpenPullRequests.complete(numbers);
        }
        return OpenPullRequests.cutShort();
    }

    private static long numberOf(JsonNode pull, RepoRef repo) {
        long number = pull.path("number").asLong(0);
        if (number < 1) throw unreadable(repo);
        return number;
    }

    private static IllegalStateException unreadable(RepoRef repo) {
        return new IllegalStateException("GitHub's list of open pull requests of " + repo.full() + " is not readable");
    }
}
