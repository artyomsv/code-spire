package dev.codespire.http;

import org.junit.jupiter.api.Test;

import java.net.http.HttpHeaders;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Which refusals carry a reset time, and which time that is. */
class HttpRateLimitTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final Instant RESET = NOW.plusSeconds(1800);
    private static final String RESET_SECOND = Long.toString(RESET.getEpochSecond());

    private static Optional<Instant> until(int status, String snippet, Map<String, String> headers) {
        HttpHeaders sent = HttpHeaders.of(headers.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, header -> List.of(header.getValue()))), (name, value) -> true);
        RuntimeException failure = new IllegalStateException("TEST refusal");
        assertSame(failure, HttpRateLimit.mark(failure, new HttpRateLimit.Refusal(status, sent, snippet, NOW)));
        return HttpRateLimit.until(failure);
    }

    @Test
    void aSpentWindowNamesItsReset() {
        assertEquals(Optional.of(RESET), until(403, "", Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset", RESET_SECOND)));
        assertEquals(Optional.of(RESET), until(429, "", Map.of("ratelimit-remaining", "0", "ratelimit-reset", RESET_SECOND)));
    }

    @Test
    void laterOfNamedWaitAndSpentWindowWins() {
        assertEquals(Optional.of(NOW.plusSeconds(3600)), until(403, "", Map.of("Retry-After", "3600",
                "x-ratelimit-remaining", "0", "x-ratelimit-reset", RESET_SECOND)));
        assertEquals(Optional.of(RESET), until(403, "", Map.of("Retry-After", "90",
                "x-ratelimit-remaining", "0", "x-ratelimit-reset", RESET_SECOND)));
    }

    @Test
    void theWaitCanBeADate() {
        assertEquals(Optional.of(RESET), until(429, "", Map.of("Retry-After", "Thu, 24 Dec 2026 10:10:00 GMT",
                "x-ratelimit-remaining", "0", "x-ratelimit-reset", RESET_SECOND)));
        assertEquals(Optional.of(NOW.plusSeconds(600)),
                until(403, "", Map.of("Retry-After", "Thu, 24 Dec 2026 10:10:00 GMT")), "a 403 that names a date is a rate limit");
    }

    @Test
    void theWaitInSecondsReadsBothFormsAndIsNeverTooShort() {
        Instant now = NOW.plusMillis(300);
        assertEquals(42, HttpRateLimit.retryAfterSeconds(retryAfter("42"), now));
        assertEquals(600, HttpRateLimit.retryAfterSeconds(retryAfter("Thu, 24 Dec 2026 10:10:00 GMT"), now));
        assertEquals(0, HttpRateLimit.retryAfterSeconds(retryAfter("Thu, 24 Dec 2026 09:00:00 GMT"), now));
        assertNull(HttpRateLimit.retryAfterSeconds(retryAfter("soon"), now));
        assertNull(HttpRateLimit.retryAfterSeconds(HttpHeaders.of(Map.of(), (name, value) -> true), now));
    }

    private static HttpHeaders retryAfter(String value) {
        return HttpHeaders.of(Map.of("Retry-After", List.of(value)), (name, sent) -> true);
    }

    @Test
    void aSecondaryLimitDoesNotWaitForAWindowThatHasRequestsLeft() {
        assertEquals(Optional.of(NOW.plusSeconds(HttpRateLimit.UNNAMED_WAIT_SECONDS)),
                until(403, "You have exceeded a secondary rate limit",
                        Map.of("x-ratelimit-remaining", "4000", "x-ratelimit-reset", RESET_SECOND)));
    }

    @Test
    void aResetThatIsNotAnEpochSecondIsNotRead() {
        Optional<Instant> aMinute = Optional.of(NOW.plusSeconds(HttpRateLimit.UNNAMED_WAIT_SECONDS));
        assertEquals(aMinute, until(429, "", Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset", "2026-12-24T10:30Z")));
        assertEquals(aMinute, until(429, "", Map.of()));
    }

    @Test
    void aRefusalForAnotherReasonIsNotARateLimit() {
        assertEquals(Optional.empty(), until(403, "Resource not accessible", Map.of("x-ratelimit-remaining", "4000")));
        assertEquals(Optional.empty(), until(404, "", Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset", RESET_SECOND)));
        assertEquals(Optional.empty(), until(503, "", Map.of("Retry-After", "30")));
    }

    @Test
    void theMarkIsFoundThroughACause() {
        RuntimeException inner = HttpRateLimit.mark(new IllegalStateException("TEST"),
                new HttpRateLimit.Refusal(429, HttpHeaders.of(Map.of("Retry-After", List.of("90")), (name, value) -> true), "", NOW));
        assertEquals(Optional.of(NOW.plusSeconds(90)), HttpRateLimit.until(new RuntimeException("TEST outer", inner)));
        assertEquals(Optional.empty(), HttpRateLimit.until(new RuntimeException("TEST")));
        assertEquals(Optional.empty(), HttpRateLimit.until(null));
    }
}
