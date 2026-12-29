package dev.codespire.http.usage;

import java.net.http.HttpHeaders;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;

/** GitHub's rate-limit signals, read in one place for the error path and for the usage counters. */
public final class GitHubLimitHeaders {

    private static final int TOO_MANY_REQUESTS = 429;
    private static final int FORBIDDEN = 403;
    private static final String RATE_LIMIT_TEXT = "rate limit";

    private GitHubLimitHeaders() {
    }

    /** GitHub signals a rate limit mostly as 403 (+Retry-After / x-ratelimit-remaining: 0), not 429. */
    public static boolean limited(int status, HttpHeaders headers, String bodySnippet) {
        if (status == TOO_MANY_REQUESTS) {
            return true;
        }
        if (status != FORBIDDEN) {
            return false;
        }
        boolean zeroRemaining = headers.firstValue("x-ratelimit-remaining").map("0"::equals).orElse(false);
        String snippet = bodySnippet == null ? "" : bodySnippet.toLowerCase(Locale.ROOT);
        return retryAt(headers, Instant.EPOCH).isPresent() || zeroRemaining || snippet.contains(RATE_LIMIT_TEXT);
    }

    /** The Retry-After header in seconds; null when it is absent or not a whole number. */
    public static Integer retryAfterSeconds(HttpHeaders headers) {
        java.util.List<String> values = headers.allValues("Retry-After");
        if (values.size() != 1 || !values.getFirst().strip().matches("[0-9]+")) return null;
        Long seconds = parseOrNull(values.getFirst());
        return seconds == null || seconds > Integer.MAX_VALUE || seconds < 0 ? null : seconds.intValue();
    }

    /**
     * When the Retry-After header says to ask again: HTTP allows a number of seconds or a date there. Empty when the
     * header is absent or is neither.
     */
    public static Optional<Instant> retryAt(HttpHeaders headers, Instant now) {
        Integer seconds = retryAfterSeconds(headers);
        return seconds != null ? Optional.of(now.plusSeconds(seconds))
                : headers.firstValue("Retry-After").map(GitHubLimitHeaders::httpDateOrNull);
    }

    /** The bucket a response reported; empty when any of its five headers is missing or not a number. */
    public static Optional<LimitSnapshot> snapshot(HttpHeaders headers, Instant observedAt) {
        String resource = headers.firstValue("x-ratelimit-resource").map(String::strip).orElse("");
        Long limit = number(headers, "x-ratelimit-limit");
        Long remaining = number(headers, "x-ratelimit-remaining");
        Long used = number(headers, "x-ratelimit-used");
        Long reset = number(headers, "x-ratelimit-reset");
        if (resource.isEmpty() || limit == null || remaining == null || used == null || reset == null) {
            return Optional.empty();
        }
        return Optional.of(new LimitSnapshot(resource, limit, remaining, used, Instant.ofEpochSecond(reset),
                observedAt));
    }

    private static Long number(HttpHeaders headers, String name) {
        return headers.firstValue(name).map(GitHubLimitHeaders::parseOrNull).orElse(null);
    }

    private static Instant httpDateOrNull(String raw) {
        try {
            return Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(raw.strip()));
        } catch (DateTimeParseException notADate) {
            return null;
        }
    }

    private static Long parseOrNull(String raw) {
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }
}
