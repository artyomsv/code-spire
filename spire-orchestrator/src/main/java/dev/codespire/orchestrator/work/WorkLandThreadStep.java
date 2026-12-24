package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import dev.codespire.orchestrator.work.WorkLandEffects.Recheck;
import dev.codespire.orchestrator.work.WorkLandEffects.ThreadClaim;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The step of a land before its merge that answers the review threads the approval listed (artyomsv/code-spire#655): who
 * may take it, and for how long it may hold the merge back. {@link WorkLandThreads} does the answering. A thread that
 * could not be answered in {@link #BOUND} stays open: the merge goes on, and where the forge requires it resolved, the
 * hand-over names it.
 */
@ApplicationScoped
public class WorkLandThreadStep {
    // The land sweep's category: its warnings are read under that name.
    private static final Logger LOG = Logger.getLogger(WorkLandSweep.class);
    /** How long failing answers hold the merge back, from the first one. */
    static final Duration BOUND = Duration.ofMinutes(10);
    private static final Duration RECHECK = Duration.ofSeconds(60);
    /** Longer than the one read and the one write that come between two looks at the claim, each at its timeout. */
    static final Duration CLAIM = Duration.ofMinutes(2);

    /** What the sweep does next: check the pull request again, hand the item over, or leave the row for a later pass. */
    enum Outcome { SETTLED, POLICY_CHANGED, WAITING }

    @Inject WorkLandApproval approval;
    @Inject WorkLandEffects effects;
    @Inject WorkLandThreads threads;
    @Inject WorkClock clock;

    /** @param observed the ticket, policy and source of now, which the approval must still stand under */
    Outcome answer(Effect effect, WorkItemEvent item, WorkItemTransitions.Observation observed) {
        ThreadClaim claim = claim(UUID.randomUUID());
        String refused = approval.claimThreads(effect, claim, observed);
        if (refused != null) return WorkLandSweep.LAND_POLICY_CHANGED.equals(refused) ? Outcome.POLICY_CHANGED : Outcome.WAITING;
        Instant since = effect.threads().failingSince();
        if (since != null && !clock.now().isBefore(since.plus(BOUND))) {
            LOG.warnf("Land effect %s goes on without an answer to every listed review thread", effect.id());
            return settled(effect, claim);
        }
        return switch (threads.answer(effect, item, () -> approval.holdsThreads(effect, claim(claim.token()), observed))) {
            case ANSWERED -> settled(effect, claim);
            case FAULTED -> retryLater(effect, claim);
            case STOPPED -> Outcome.WAITING;
        };
    }

    private ThreadClaim claim(UUID token) {
        Instant now = clock.now();
        return new ThreadClaim(token, now, now.plus(CLAIM));
    }

    private Outcome settled(Effect effect, ThreadClaim claim) {
        return effects.threadsSettled(effect, claim, clock.now()) ? Outcome.SETTLED : Outcome.WAITING;
    }

    /** The next pass, or the end of the bound when that comes first. */
    private Outcome retryLater(Effect effect, ThreadClaim claim) {
        Instant now = clock.now();
        Instant since = effect.threads().failingSince() == null ? now : effect.threads().failingSince();
        Instant end = since.plus(BOUND), next = now.plus(RECHECK);
        effects.threadsFailed(effect, claim, new Recheck(since, next.isBefore(end) ? next : end));
        return Outcome.WAITING;
    }
}
