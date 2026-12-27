package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestLander.OpenPullRequests;
import dev.codespire.contract.scm.RepoRef;

import java.io.UncheckedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

/**
 * The numbers of a repository's open pull requests, {@code GET /pulls?state=open}, page by page
 * (artyomsv/code-spire#777). After {@value #MAX_PAGES} full pages the next one is asked for only to see whether it is
 * empty: if not, the list is cut short, which says nothing about any pull request. A page that fails, or that is not a
 * list of numbered pull requests, fails the read.
 *
 * <p>The oldest come first, so one opened while the pages are read is added at the end. One closed meanwhile still moves
 * the later ones a place forward, and one of them can be missed: the caller reads a missing one alone.
 *
 * <p>All pages share one time limit, their bodies included. The hourly check reads one repository after another and
 * never runs twice at once, so one answer that stalls would stop it for good.
 */
final class GitHubOpenPullRequests {

    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 30;
    static final Duration LIMIT = Duration.ofMinutes(2);

    private final GitHubClient client;
    private final long end;

    /** @param limit for all pages together, counted from now */
    GitHubOpenPullRequests(GitHubClient client, Duration limit) {
        this.client = client;
        this.end = System.nanoTime() + limit.toNanos();
    }

    OpenPullRequests read(RepoRef repo) {
        String path = "/repos/" + repo.full() + "/pulls?state=open&sort=created&direction=asc&per_page=" + PAGE_SIZE
                + "&page=";
        Set<Long> numbers = new HashSet<>();
        for (int page = 1; ; page++) {
            JsonNode pulls = page(path + page);
            if (!pulls.isArray()) throw unreadable(repo);
            if (page > MAX_PAGES && !pulls.isEmpty()) return OpenPullRequests.cutShort();
            for (JsonNode pull : pulls) {
                numbers.add(numberOf(pull, repo));
            }
            if (pulls.size() < PAGE_SIZE) return OpenPullRequests.complete(numbers);
        }
    }

    private JsonNode page(String path) {
        Duration left = Duration.ofNanos(end - System.nanoTime());
        if (left.isNegative() || left.isZero()) {
            throw new UncheckedIOException(new HttpTimeoutException("GitHub API GET " + path
                    + " was not made: the pages before it used the whole time limit"));
        }
        return client.getJsonWithin(path, left);
    }

    private static long numberOf(JsonNode pull, RepoRef repo) {
        long number = GitHubOnePullRequest.numberOf(pull);
        if (number < 1) throw unreadable(repo);
        return number;
    }

    private static IllegalStateException unreadable(RepoRef repo) {
        return new IllegalStateException("GitHub's list of open pull requests of " + repo.full() + " is not readable");
    }
}
