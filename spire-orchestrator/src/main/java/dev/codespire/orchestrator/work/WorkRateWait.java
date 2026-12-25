package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.http.HttpRateLimit;
import dev.codespire.worksource.WorkSourceException;
import java.time.Duration;
import java.time.Instant;

/** How long work waits for a tracker that refused a read for its rate limit, and how often before that is a failure. */
final class WorkRateWait {
    /** The evidence failure of a read that the tracker's rate limit refused. */
    static final String REASON = "tracker_rate_limited";
    /** Work that stopped because the limit still refused it after the waits. Nothing waits for it any more, so it is not {@link #REASON}. */
    static final String PERSISTED = "tracker_rate_limit_persisted";
    /** Waits in a row that are not counted as tries. A forge's window is an hour, so this is most of a working day. */
    static final int MAX_WAITS = 6;
    private static final Duration LEAST = Duration.ofSeconds(30);
    /** For a forge that says it limits the account and not until when. */
    private static final Duration UNSTATED = Duration.ofSeconds(60);
    /** A little over the longest window a forge has, so a wrong reset time or clock cannot stop work for longer. */
    private static final Duration MOST = Duration.ofMinutes(65);

    private WorkRateWait() {}

    /** When the tracker or the forge answers again, or null when this failure is not a rate limit. */
    static Instant retryAtOf(Throwable failure) {
        if (failure instanceof ScmApiException refused && refused.isRateLimited()) {
            Integer seconds = refused.retryAfterSeconds();
            if (seconds != null) return Instant.now().plusSeconds(seconds);
            return HttpRateLimit.until(failure).orElseGet(() -> Instant.now().plus(UNSTATED));
        }
        return WorkSourceException.retryAtOf(failure);
    }

    static Instant bounded(Instant retryAt, Instant now) {
        Instant earliest = now.plus(LEAST), latest = now.plus(MOST);
        if (retryAt.isBefore(earliest)) return earliest;
        return retryAt.isAfter(latest) ? latest : retryAt;
    }
}
