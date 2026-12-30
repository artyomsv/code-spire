package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.logging.Logger;

/**
 * A build or a delivery whose ticket could not be read waits for the tracker (artyomsv/code-spire#825). No answer is not
 * a "no": before, an outage of one minute threw a finished build away. After {@link #LONGEST} the read is taken as the
 * answer, so a tracker that never answers still ends the work by its name.
 *
 * <p>The waits are in memory: a restart, or another orchestrator, reads at once and counts from the start. That costs one
 * read and time, never the work.
 */
@ApplicationScoped
class WorkUnreadTicket {

    /** Longer than the window of a rate limit, which is an hour. */
    static final Duration LONGEST = Duration.ofHours(2);
    static final Duration PAUSE = Duration.ofMinutes(1);
    /** Work that ended while it waited is asked for no more, so its entry is dropped by age. */
    private static final Duration FORGOTTEN = Duration.ofDays(1);
    private static final Logger LOG = Logger.getLogger(WorkUnreadTicket.class);

    private record Wait(Instant since, Instant next) {
    }

    @Inject
    WorkClock clock;

    private final Map<UUID, Wait> waits = new ConcurrentHashMap<>();

    /** Whether the tracker gave no answer. A source that is switched off is an answer. */
    static boolean isUnread(WorkItemTransitions.Observation observed) {
        if (!observed.source().enabled()) {
            return false;
        }
        String ticket = observed.evidence().failure();
        return ticket == null ? "artifacts_unavailable".equals(observed.artifacts().failure())
                : WorkEvidence.TRANSIENT.contains(ticket);
    }

    /** Asked before the tracker is read: whether the next read of this attempt is not due yet. */
    boolean isPaused(UUID attempt) {
        Wait wait = waits.get(attempt);
        return wait != null && clock.now().isBefore(wait.next());
    }

    /** Asked with what was read. @return whether this attempt steps aside and is tried again later */
    boolean mustWait(UUID attempt, WorkItemTransitions.Observation observed) {
        Wait before = waits.remove(attempt);
        if (!isUnread(observed)) {
            return false;
        }
        Instant now = clock.now();
        Instant since = before == null ? now : before.since();
        if (!now.isBefore(since.plus(LONGEST))) {
            return false;
        }
        Instant next = nextRead(observed, now);
        waits.values().removeIf(old -> old.since().isBefore(now.minus(FORGOTTEN)));
        waits.put(attempt, new Wait(since, next));
        LOG.warnf("attempt %s waits: its ticket could not be read since %s; the next read is at %s", attempt, since, next);
        return true;
    }

    private static Instant nextRead(WorkItemTransitions.Observation observed, Instant now) {
        Instant reset = observed.evidence().failure() == null ? observed.artifacts().retryAt() : observed.evidence().retryAt();
        return reset == null ? now.plus(PAUSE) : WorkRateWait.bounded(reset, now);
    }
}
