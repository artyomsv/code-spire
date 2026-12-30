package dev.codespire.scm.github;

import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.http.HttpRateLimit;
import dev.codespire.http.usage.GitHubLimitHeaders;

import java.net.http.HttpResponse;

/** Non-2xx response from the GitHub API. 404 on a diff means the commit was force-pushed away. */
public class GitHubApiException extends RuntimeException implements ScmApiException {

    private final int status;
    private final boolean rateLimited;
    private final Integer retryAfterSeconds;
    private final String detail;
    private final boolean contentCreationLimited;

    @Override
    public boolean isContentCreationLimited() {
        return contentCreationLimited;
    }

    public GitHubApiException(int status, String method, String path) {
        this(status, method, path, null);
    }

    /** {@code detail} is a truncated, secret-free response-body snippet or guard reason. */
    public GitHubApiException(int status, String method, String path, String detail) {
        this(status, method, path, detail, false, null);
    }

    /** rateLimited marks GitHub's 403-shaped (secondary) and GraphQL rate limits explicitly. */
    public GitHubApiException(int status, String method, String path, String detail,
                              boolean rateLimited, Integer retryAfterSeconds) {
        this(new Request(status, method, path), detail, new Limit(rateLimited, retryAfterSeconds, false));
    }

    private record Request(int status, String method, String path) {}
    private record Limit(boolean limited, Integer seconds, boolean content) {}

    private GitHubApiException(Request request, String detail, Limit limit) {
        super(message(request.status(), request.method(), request.path(), detail));
        this.contentCreationLimited = limit.content();
        this.status = request.status();
        this.rateLimited = limit.limited();
        this.retryAfterSeconds = limit.seconds();
        this.detail = detail;
    }

    /** A refused request. GitHub signals rate limits mostly as 403 (+Retry-After / x-ratelimit-remaining: 0), not 429. */
    static GitHubApiException of(String method, String path, HttpResponse<String> response) {
        String snippet = bodySnippet(response.body());
        boolean rateLimited = GitHubLimitHeaders.limited(response.statusCode(), response.headers(), snippet);
        // A failed GET may follow an accepted POST, even when it reports the same limit.
        String message = response.body() == null ? "" : response.body().toLowerCase(java.util.Locale.ROOT);
        boolean content = rateLimited && "POST".equals(method)
                && path.matches("/repos/[^/]+/[^/]+/pulls/[0-9]+/(reviews|comments)")
                && response.headers().allValues("x-ratelimit-remaining").stream().noneMatch("0"::equals)
                && message.contains("secondary rate limit")
                && (message.contains("content creation") || message.contains("content-creation")
                    || message.contains("creating content") || message.contains("create content")
                    || message.contains("creating more content") || message.contains("create more content")
                    || message.contains("creating too much content"));
        return HttpRateLimit.mark(new GitHubApiException(new Request(response.statusCode(), method, path),
                content ? "Content creation limited" : snippet, new Limit(rateLimited,
                GitHubLimitHeaders.retryAfterSeconds(response.headers()), content)), response);
    }

    /** Truncated response-body excerpt for error messages — no headers, so no secrets. */
    private static String bodySnippet(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String cleaned = body.replaceAll("\\s+", " ").trim();
        return cleaned.length() <= 500 ? cleaned : cleaned.substring(0, 500) + "...";
    }

    private static String message(int status, String method, String path, String detail) {
        return "GitHub API " + method + " " + path + " failed with HTTP " + status
                + (detail == null || detail.isBlank() ? "" : ": " + detail);
    }

    /** The truncated response-body snippet or guard reason, without the method and path. */
    public String detail() {
        return detail;
    }

    @Override
    public int status() {
        return status;
    }

    @Override
    public boolean isRateLimited() {
        return status == 429 || rateLimited;
    }

    /** A rate limit can be a 403 here, which on its own reads as a missing permission. */
    @Override
    public String reason() {
        return isRateLimited() ? "rate limited, HTTP " + status : ScmApiException.super.reason();
    }

    /**
     * GitHub answers 406 when it will not generate a diff because the PR is too large. Only the
     * diff endpoints negotiate a non-JSON media type here, so a 406 from this client is always
     * that — the JSON calls cannot produce one.
     */
    @Override
    public boolean isDiffTooLarge() {
        return status == 406;
    }

    @Override
    public Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
