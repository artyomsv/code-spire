package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.orchestrator.work.WorkLandDecision.Next;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/**
 * The merge claim of a land attempt (M4 land, spec §7.3): the approval is re-observed before the merge is claimed, as
 * delivery re-observes before its permit, and the claim commits {@code uncertain} before the merge call.
 */
@ApplicationScoped
public class WorkLandApproval {
    private static final String AUTHORITY_CHANGED = "authority_changed_during_read";

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkLandReads reads;
    @Inject WorkItemTransitions transitions;

    /** Continued land binds both merge and repair to the approved branches. Only merge needs green checks.
     * An unreadable branch returns null so the sweep retries the read before acting. */
    Next recheck(Effect effect, Next next, LandState pr) {
        if (!(next instanceof Next.Merge || next instanceof Next.Fix)) return next;
        List<EventEnvelope> history = store.history(effect.item());
        if (!WorkContinuedLand.continued(history)) return next;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (!WorkLandSweep.atAttempt(item, effect)) return new Next.Hand(WorkLandSweep.WORK_ITEM_CHANGED);
        String failure = next instanceof Next.Merge ? reads.approvalFailure(item, pr) : reads.targetFailure(item, pr);
        if (failure == null) return next;
        if ("land_read_failed".equals(failure)) return null;
        if ("land_checks_required".equals(failure)) return new Next.Wait();
        return new Next.Hand("land_head_moved");
    }

    /**
     * Commits {@code uncertain} before the merge call, under the item lock, and only while the item is still at this
     * attempt and its approval still stands: a takeover that refused the row first wins, and a merge that was claimed is
     * never re-sent blind. Locks the source and policy first, in the order every transition takes them.
     *
     * @return null when claimed; {@link WorkLandSweep#LAND_POLICY_CHANGED} when the approval no longer stands; any
     *     other reason leaves the row for the next pass
     */
    String claim(Effect effect, String method, WorkItemTransitions.Observation observed) {
        return claimed(effect, observed, c -> WorkLandEffects.claimMerge(c, effect, method));
    }

    /**
     * Claims the review threads the approval covers for one pass (artyomsv/code-spire#655), under the same lock and the
     * same checks as {@link #claim}.
     *
     * @return null when claimed, else a reason as {@link #claim} gives it; a claim another pass holds is no refusal of the
     *     approval, so the row waits
     */
    String claimThreads(Effect effect, WorkLandEffects.ThreadClaim claim, WorkItemTransitions.Observation observed) {
        return claimed(effect, observed, c -> WorkLandEffects.claimThreads(c, effect, claim));
    }

    /**
     * Asked before each write on a thread, with the checks of {@link #claimThreads}: false once the land was stopped, the
     * source or the policy changed since {@code observed}, or another pass took the threads. The next pass observes again,
     * and takes the threads once the claim has ended. The ticket's labels are read once for each pass, not here.
     */
    boolean holdsThreads(Effect effect, WorkLandEffects.ThreadClaim claim, WorkItemTransitions.Observation observed) {
        return claimed(effect, observed, c -> WorkLandEffects.renewThreads(c, effect, claim)) == null;
    }

    /** A write on the land row that must see the approval stand, on the connection that holds the locks. */
    private interface Claim { boolean on(Connection c) throws SQLException; }

    private String claimed(Effect effect, WorkItemTransitions.Observation observed, Claim claim) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
<<<<<<< HEAD
                if (!transitions.current(c, observed)) return AUTHORITY_CHANGED;
                WorkItemTransitions.lockItem(c, effect.item());
                List<EventEnvelope> history = store.history(effect.item());
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                if (!WorkLandSweep.atAttempt(item, effect)) return WorkLandSweep.WORK_ITEM_CHANGED;
                if (!stands(history, effect, observed)) return WorkLandSweep.LAND_POLICY_CHANGED;
                if (WorkContinuedLand.continued(history) && (!WorkLandReads.owned(item, observed.source())
                        || !reads.reviewed(c, item) || WorkReadmission.mergeUnconfirmed(c, item)
                        || WorkLandReads.pendingMerge(c, item)))
                    return WorkLandSweep.LAND_POLICY_CHANGED;
                return WorkLandEffects.claimMerge(c, effect, method) ? null : WorkLandSweep.WORK_ITEM_CHANGED;
=======
                String refused = refusal(c, effect, observed);
                if (refused != null) return refused;
                return claim.on(c) ? null : WorkLandSweep.WORK_ITEM_CHANGED;
>>>>>>> spire-base-c86da9396b1a804f7346a955684046723c0c6d1a
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

<<<<<<< HEAD
    /** The selection, the policy revision and the source the land attempt started under, with an explicit approval of this exact head. */
=======
    private String refusal(Connection c, Effect effect, WorkItemTransitions.Observation observed) throws SQLException {
        if (!transitions.current(c, observed)) return AUTHORITY_CHANGED;
        WorkItemTransitions.lockItem(c, effect.item());
        List<EventEnvelope> history = store.history(effect.item());
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (!WorkLandSweep.atAttempt(item, effect)) return WorkLandSweep.WORK_ITEM_CHANGED;
        return stands(history, effect, observed) ? null : WorkLandSweep.LAND_POLICY_CHANGED;
    }

    /** The selection, the policy revision and the source the land attempt started under, with land still {@code approve}. */
>>>>>>> spire-base-c86da9396b1a804f7346a955684046723c0c6d1a
    private boolean stands(List<EventEnvelope> history, Effect effect, WorkItemTransitions.Observation observed) {
        if (!observed.source().enabled()) return false;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkItemEvent admitted = WorkItemTransitions.facts(history).stream()
                .filter(event -> "PHASE_STARTED".equals(event.milestone()) && effect.id().equals(event.progress().attemptId()))
                .findFirst().orElse(null);
        if (admitted == null || item.gate() == null || !item.gate().equals(admitted.gate())
                || !"APPROVED".equals(item.gate().state()) || !"land".equals(item.gate().phase())
                || item.gate().generation() != effect.generation() || !effect.approvedHead().equals(item.gate().artifact())
                || !effect.approvedHead().equals(item.progress().execution().head())
                || effect.pullRequest() != item.progress().execution().pullRequest().number()
                || !item.gate().authority().sameDecisionAuthority(WorkItemTransitions.authority(observed.source()))) return false;
        WorkPolicy.Selection selection = transitions.select(observed, item);
        return selection.equals(admitted.policy()) && observed.policy().revision() == admitted.policyRevision()
                && WorkContinuedLand.authorized(selection, history);
    }
}
