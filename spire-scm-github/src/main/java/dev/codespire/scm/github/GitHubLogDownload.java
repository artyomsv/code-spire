package dev.codespire.scm.github;

import dev.codespire.contract.scm.LogTail;

import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One log read across all its redirects. Start the body clock before the HTTP meter processes the response. */
final class GitHubLogDownload implements HttpResponse.BodyHandler<InputStream> {
    private static final int MAX_ATTEMPTS = 2;

    record Limits(Duration total, Duration body) {}

    private final GitHubClient client;
    private final String path;
    private final String jobId;
    private final long end;
    private final long bodyNanos;
    private volatile long bodyEnd;

    GitHubLogDownload(GitHubClient client, String path, Limits limits, String jobId) {
        this.jobId = jobId;
        this.client = client;
        this.path = path;
        this.end = System.nanoTime() + limits.total().toNanos();
        this.bodyNanos = limits.body().toNanos();
    }

    String path() {
        return path;
    }

    @Override
    public HttpResponse.BodySubscriber<InputStream> apply(HttpResponse.ResponseInfo info) {
        long now = System.nanoTime();
        bodyEnd = now + Math.min(bodyNanos, end - now);
        return HttpResponse.BodySubscribers.ofInputStream();
    }

    LogTail read(int maxBytes) {
        GitHubRedirects redirects = new GitHubRedirects(client.baseUri, "GET", path);
        return read(maxBytes, redirects);
    }

    LogTail read(int maxBytes, GitHubRedirects redirects) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return download(maxBytes, redirects);
            } catch (BodyTail.Expired expired) {
                // Only a local body expiry can restart the original GET. Keep the same absolute end.
                if (Thread.currentThread().isInterrupted() || end - System.nanoTime() <= 0) break;
            }
        }
        throw new GitHubApiException(408, "GET", path, "the body was not read within its deadline");
    }

    private LogTail download(int maxBytes, GitHubRedirects redirects) throws BodyTail.Expired {
        URI target = URI.create(client.baseUri + path);
        for (int hop = 0; hop <= GitHubClient.MAX_REDIRECTS; hop++) {
            HttpResponse<InputStream> response = headers(target);
            int status = response.statusCode();
            if (status / 100 == 2) {
                return BodyTail.read(response, new BodyTail.Ask(maxBytes, bodyEnd, path, jobId));
            }
            BodyTail.closeQuietly(response.body());
            if (status / 100 != 3) throw new GitHubApiException(status, "GET", path);
            target = redirects.resolveLocation(target, response);
            validate(redirects, target, status);
        }
        throw new GitHubApiException(310, "GET", path);
    }

    // Native DNS can outlive cancellation. Only the waiting caller can send the next GET.
    private void validate(GitHubRedirects redirects, URI target, int status) {
        FutureTask<Void> check = new FutureTask<>(() -> redirects.requireSafeRedirectTarget(target, status), null);
        try {
            remaining();
            Thread.ofVirtual().start(check);
            check.get(remaining(), TimeUnit.NANOSECONDS);
            remaining();
        } catch (TimeoutException expired) {
            throw new GitHubApiException(408, "GET", path);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted validating GitHub log redirect", interrupted);
        } catch (ExecutionException failure) {
            remaining();
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failure.getCause());
        } finally {
            check.cancel(true);
        }
    }

    private long remaining() {
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Interrupted reading GitHub log");
        long left = end - System.nanoTime();
        if (left <= 0) throw new GitHubApiException(408, "GET", path);
        return left;
    }

    private HttpResponse<InputStream> headers(URI target) {
        long left = remaining();
        try {
            return client.logResponse(this, target, Duration.ofNanos(left));
        } catch (UncheckedIOException failure) {
            if (failure.getCause() instanceof HttpTimeoutException) throw new GitHubApiException(408, "GET", path);
            throw failure;
        }
    }
}
