package dev.codespire.http.usage;

import org.junit.jupiter.api.Test;

import java.net.http.HttpHeaders;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubLimitHeadersTest {

    private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");
    private static final HttpHeaders NONE = TestHeaders.of();

    @Test
    void readsTheBucketAResponseReported() {
        assertEquals(new LimitSnapshot("core", 5000, 4990, 10, Instant.ofEpochSecond(1797000000L), T0),
                GitHubLimitHeaders.snapshot(TestHeaders.coreBucket(4990), T0).orElseThrow());
    }

    @Test
    void aResetThatIsNotANumberGivesNoSnapshot() {
        HttpHeaders headers = TestHeaders.of("x-ratelimit-resource", "core", "x-ratelimit-limit", "5000",
                "x-ratelimit-remaining", "4990", "x-ratelimit-used", "10", "x-ratelimit-reset", "abc");
        assertTrue(GitHubLimitHeaders.snapshot(headers, T0).isEmpty());
    }

    @Test
    void aResponseWithNoResourceGivesNoSnapshot() {
        HttpHeaders headers = TestHeaders.of("x-ratelimit-limit", "5000", "x-ratelimit-remaining", "4990",
                "x-ratelimit-used", "10", "x-ratelimit-reset", "1797000000");
        assertTrue(GitHubLimitHeaders.snapshot(headers, T0).isEmpty());
    }

    @Test
    void aResponseWithNoLimitHeadersGivesNoSnapshot() {
        assertTrue(GitHubLimitHeaders.snapshot(NONE, T0).isEmpty());
    }

    @Test
    void status429IsLimited() {
        assertTrue(GitHubLimitHeaders.limited(429, NONE, ""));
    }

    @Test
    void status403IsLimitedWithRetryAfterOrNothingLeftOrTheWords() {
        assertTrue(GitHubLimitHeaders.limited(403, TestHeaders.of("Retry-After", "60"), ""));
        assertTrue(GitHubLimitHeaders.limited(403, TestHeaders.of("x-ratelimit-remaining", "0"), ""));
        assertTrue(GitHubLimitHeaders.limited(403, NONE, "API rate limit exceeded for user"));
    }

    @Test
    void aPlain403IsNotLimited() {
        assertFalse(GitHubLimitHeaders.limited(403, NONE, "Resource not accessible by personal access token"));
        assertFalse(GitHubLimitHeaders.limited(403, TestHeaders.of("x-ratelimit-remaining", "12"), ""));
    }

    @Test
    void anotherStatusIsNotLimitedEvenWithNothingLeft() {
        assertFalse(GitHubLimitHeaders.limited(404, TestHeaders.of("x-ratelimit-remaining", "0"), ""));
        assertFalse(GitHubLimitHeaders.limited(200, TestHeaders.of("Retry-After", "60"), "rate limit"));
    }

    @Test
    void retryAfterIsSecondsOrNull() {
        assertEquals(60, GitHubLimitHeaders.retryAfterSeconds(TestHeaders.of("Retry-After", "60")));
        assertNull(GitHubLimitHeaders.retryAfterSeconds(TestHeaders.of("Retry-After", "soon")));
        for (String invalid : java.util.List.of("-1", "+60", "1.5", "2147483648", "60, 90")) {
            assertNull(GitHubLimitHeaders.retryAfterSeconds(TestHeaders.of("Retry-After", invalid)));
        }
        assertNull(GitHubLimitHeaders.retryAfterSeconds(NONE));
    }

    @Test
    void retryAtReadsSecondsAndADateAndNothingElse() {
        assertEquals(T0.plusSeconds(60), GitHubLimitHeaders.retryAt(TestHeaders.of("Retry-After", "60"), T0).orElseThrow());
        assertEquals(T0.plusSeconds(300),
                GitHubLimitHeaders.retryAt(TestHeaders.of("Retry-After", "Sat, 19 Dec 2026 10:05:00 GMT"), T0).orElseThrow());
        assertTrue(GitHubLimitHeaders.retryAt(TestHeaders.of("Retry-After", "soon"), T0).isEmpty());
        assertTrue(GitHubLimitHeaders.retryAt(NONE, T0).isEmpty());
    }
}
