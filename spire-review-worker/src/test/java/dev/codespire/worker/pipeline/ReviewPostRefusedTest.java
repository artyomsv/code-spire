package dev.codespire.worker.pipeline;

import dev.codespire.scm.github.GitHubApiException;
import dev.codespire.http.HttpRateLimit;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The wait of a refused review, in each form a forge names it (artyomsv/code-spire#721). */
class ReviewPostRefusedTest {

    @Test
    void theResetOfASpentWindowIsAWaitAsWell() {
        long reset = Instant.now().getEpochSecond() + 3600;
        GitHubApiException refusal = HttpRateLimit.mark(new GitHubApiException(403, "POST", "/reviews", "TEST", true, null),
                new Response(Map.of("x-ratelimit-remaining", List.of("0"), "x-ratelimit-reset", List.of(Long.toString(reset)))));

        int wait = new ReviewPostRefused(refusal).retryAfterSeconds();
        assertTrue(wait > 3500 && wait <= 3601, "about an hour, was " + wait);
    }

    @Test
    void shorterRetryAfterCannotHideTheSpentWindowReset() {
        long reset = Instant.now().getEpochSecond() + 3600;
        GitHubApiException refusal = HttpRateLimit.mark(new GitHubApiException(403, "POST", "/reviews", "TEST", true, 90),
                new Response(Map.of("Retry-After", List.of("90"), "x-ratelimit-remaining", List.of("0"),
                        "x-ratelimit-reset", List.of(Long.toString(reset)))));
        assertTrue(ReviewPostRefused.delay(refusal) > 3500);
    }

    @Test
    void aRefusalThatWasNotMarkedKeepsItsOwnSeconds() {
        assertEquals(90, new ReviewPostRefused(new GitHubApiException(403, "POST", "/reviews", "TEST", true, 90)).retryAfterSeconds());
        assertNull(new ReviewPostRefused(new GitHubApiException(429, "POST", "/reviews")).retryAfterSeconds());
    }

    @Test
    void boundedPostsHonorHttpDatesAndQuotaReset() {
        Instant future = Instant.now().plusSeconds(7200);
        String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                future.atZone(java.time.ZoneOffset.UTC));
        for (Response response : List.of(new Response(Map.of("Retry-After", List.of(date))),
                new Response(Map.of("x-ratelimit-remaining", List.of("0"),
                        "x-ratelimit-reset", List.of(Long.toString(future.getEpochSecond())))))) {
            GitHubApiException refusal = HttpRateLimit.mark(
                    new GitHubApiException(403, "POST", "/reviews", "TEST", true, null), response);
            dev.codespire.contract.command.ActionCommand.PostComments command =
                    new dev.codespire.contract.command.ActionCommand.PostComments("review",
                            new dev.codespire.contract.scm.RepoRef("owner", "repo"), 1, "head", null, null);
            assertTrue(ReviewDelivery.postFailure(command, refusal).retryAfterSeconds() > 7100);
        }
    }

    /** Only the status, the headers and the body are read. */
    private record Response(Map<String, List<String>> named) implements HttpResponse<String> {
        @Override
        public int statusCode() {
            return 403;
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(named, (name, value) -> true);
        }

        @Override
        public String body() {
            return "TEST rate limit";
        }

        @Override
        public HttpRequest request() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<HttpResponse<String>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            throw new UnsupportedOperationException();
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_2;
        }
    }
}
