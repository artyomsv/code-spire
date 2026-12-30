package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.logging.Logger;

/**
 * What a build or a delivery may do while its ticket or its bound texts give no answer (artyomsv/code-spire#825). No
 * answer is not a "no": before, an outage of one minute threw a finished build away. After {@link #LONGEST} the missing
 * read is taken as the answer, so a tracker that never answers still ends the work by its name.
 *
 * <p>The claim asks, under its locks and with its refusal: a "no" that is known is never put off by an answer that is
 * missing. The waits are in memory: a restart, or another orchestrator, reads at once and counts from the start. That
 * costs one read and time, never the work.
 */
@ApplicationScoped
class WorkUnreadTicket {

    /** Longer than the window of a rate limit, which is an hour. */
    static final Duration LONGEST = Duration.ofHours(2);
    static final Duration PAUSE = Duration.ofMinutes(1);
    private static final Duration OUTAGE_GAP = Duration.ofHours(3);
    /** The policy or the labels are not those that admitted the attempt. Each caller has its own word for it. */
    static final String POLICY_CHANGED = "policy_changed";
    /** Work that ended while it waited is asked for no more, so its entry is dropped by age. */
    private static final Duration FORGOTTEN = Duration.ofDays(1);
    private static final Duration CLEANUP = Duration.ofHours(1);
    private static final Logger LOG = Logger.getLogger(WorkUnreadTicket.class);

    /** Only a failed read advances lastRead. The first failure of this outage sets the deadline. */
    private record Wait(Instant since, Instant lastRead, Instant next, String failure) {
        Wait merge(Wait fresh) {
            if (!fresh.lastRead().isBefore(lastRead.plus(OUTAGE_GAP))) {
                return fresh;
            }
            return new Wait(since, fresh.lastRead(), fresh.next(), fresh.failure());
        }
    }

    @Inject
    WorkClock clock;
    @Inject
    WorkItemTransitions transitions;
    @Inject
    WorkSourceRegistry sources;
    @Inject
    WorkPolicyRegistry policies;

    private final Map<UUID, Wait> waits = new ConcurrentHashMap<>();
    private volatile Instant nextCleanup = Instant.EPOCH;

    /**
     * What is known for this attempt now. Until the next read is due the tracker is not asked: the source and the policy
     * are read here, and the last failure stands for the ticket.
     */
    WorkItemTransitions.Observation observe(UUID attempt, WorkItemEvent item) {
        Wait wait = waits.get(attempt);
        if (wait != null && clock.now().isBefore(wait.next())) {
            WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElse(null);
            if (source != null && source.enabled()) {
                return new WorkItemTransitions.Observation(source, policies.get(source.repositoryId()),
                        new WorkEvidence(item.issue(), List.of(), wait.failure()), WorkArtifacts.Evidence.absent(), item.preparation());
            }
        }
        WorkItemTransitions.Observation observed = transitions.observe(item);
        note(attempt, observed);
        return observed;
    }

    /** Whether the ticket and its bound texts were read. Without them the claim refuses or waits. */
    static boolean isAnswered(WorkItemTransitions.Observation observed) {
        return observed.evidence().failure() == null && observed.artifacts().failure() == null;
    }

    /** Why the observed authority refuses an attempt, or null. What is known comes before what could not be read. */
    String refusal(WorkItemTransitions.Observation observed, WorkItemEvent item, WorkItemEvent admitted) {
        if (observed.policy().revision() != admitted.policyRevision()) {
            return POLICY_CHANGED;
        }
        if (observed.evidence().failure() != null) {
            return observed.evidence().failure();
        }
        return transitions.select(observed, item).equals(admitted.policy()) ? observed.artifacts().failure() : POLICY_CHANGED;
    }

    /** Whether this refusal is only the missing answer, and the attempt may still wait for it. */
    boolean mustWait(UUID attempt, String refusal) {
        Wait wait = waits.get(attempt);
        return wait != null && wait.failure().equals(refusal) && clock.now().isBefore(wait.since().plus(LONGEST));
    }

    private void note(UUID attempt, WorkItemTransitions.Observation observed) {
        String failure = unanswered(observed);
        if (failure == null) {
            waits.remove(attempt);
            return;
        }
        Instant now = clock.now();
        forgetOld(now);
        Instant next = nextRead(observed, now);
        Wait noted = waits.merge(attempt, new Wait(now, now, next, failure), Wait::merge);
        LOG.warnf("attempt %s: its ticket could not be read (%s) since %s; the next read is at %s", attempt, failure, noted.since(), next);
    }

    /** The failure of a read that got no answer; null when it got one, a refusal included. */
    private static String unanswered(WorkItemTransitions.Observation observed) {
        String ticket = observed.evidence().failure();
        if (ticket != null) {
            return WorkEvidence.TRANSIENT.contains(ticket) ? ticket : null;
        }
        return observed.artifacts().unanswered() ? observed.artifacts().failure() : null;
    }

    private static Instant nextRead(WorkItemTransitions.Observation observed, Instant now) {
        Instant reset = observed.evidence().failure() == null ? observed.artifacts().retryAt() : observed.evidence().retryAt();
        return reset == null ? now.plus(PAUSE) : WorkRateWait.bounded(reset, now);
    }

    private void forgetOld(Instant now) {
        if (now.isBefore(nextCleanup)) {
            return;
        }
        nextCleanup = now.plus(CLEANUP);
        Instant oldest = now.minus(FORGOTTEN);
        waits.values().removeIf(wait -> wait.since().isBefore(oldest));
    }
}
