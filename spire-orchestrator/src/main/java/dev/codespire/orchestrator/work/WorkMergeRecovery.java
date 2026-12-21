package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.MergeOutcome;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkLanding;
import dev.codespire.orchestrator.factory.LandSettings;
import dev.codespire.orchestrator.factory.MachineAccounts;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.work.WorkLandDecision.Next;
import dev.codespire.orchestrator.work.WorkLandEffects.Detail;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import dev.codespire.orchestrator.work.WorkLandEffects.Merge;
import dev.codespire.orchestrator.work.WorkLandEffects.Recheck;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

@ApplicationScoped
class WorkMergeRecovery {
    @Inject WorkLandSweep sweep;
    @Inject WorkItemTransitions transitions;
    @Inject WorkLandEffects effects;
    @Inject WorkClock clock;

    /**
     * uncertain: a merge was sent and its answer is unknown, so this only reads. Merged → recorded as the factory's
     * only when it is the factory's (see {@link WorkLandTarget#mergedByFactory}), else as the merger GitHub names; open
     * at the approved head → back to checking, which may merge on a later pass, since the sha pin makes a second merge
     * of other code impossible, or, on an item no longer at this attempt, read again (see {@link #heldOpen}); anything
     * else → handed. Runs on a suspended item too (Review Focus 13).
     */
    void recover(Effect effect, WorkItemEvent item, WorkLandTarget target) {
        LandState pr = target.read(effect);
        if (pr == null) { sweep.failed(effect, "land_read_failed"); return; }
        if (pr.merged()) {
            if (!target.mergedByFactory(effect, item, pr)) { sweep.found(effect, pr, pr.mergedBy()); return; }
            // A row claimed before the method was kept with the claim names none.
            String sent = effect.method() == null ? WorkLanding.UNKNOWN_METHOD : effect.method();
            if (sweep.markMerged(effect, new Merge(pr.mergeCommitSha(), WorkLanding.FACTORY, sent, pr.headSha()))) sweep.advance(effect.id());
            return;
        }
        if ("closed".equals(pr.state())) { sweep.settle(effect, new Next.Closed(), new WorkLandSweep.Seen(pr, null)); return; }
        if (!effect.approvedHead().equals(pr.headSha())) { sweep.hand(effect, "land_head_moved", new Detail(null, pr.checks())); return; }
        recheck(effect, null, Read.OPEN);
    }

    /** An open read can re-arm only the same active attempt. Stop can race the read. */
    enum Read { OPEN, CONFLICT }

    void recheck(Effect effect, String reason, Read read) {
        transitions.underLock(effect.item(), (c, history, current) -> {
            if (WorkLandSweep.atAttempt(current, effect)) {
                if (read == Read.OPEN) effects.retryUnconfirmed(effect);
                else effects.move(effect, "checking", reason);
            } else if (read == Read.CONFLICT) effects.move(effect, "refused", "land_head_moved");
            else heldOpen(effect, current);
            return new WorkItemTransitions.Outcome(200, current.reason(), current);
        });
    }

    /**
     * A sent merge on an item taken over, its pull request still open at the approved head. GitHub can still finish the
     * merge (A5), and the factory's own merged webhook is left to this row, so the row keeps reading and resume stays
     * refused. Once the head moves or the pull request closes no merge can follow; after {@link WorkLandSweep#FAILURE_BOUND} of
     * open reads the row is refused as the takeover's.
     */
    private void heldOpen(Effect effect, WorkItemEvent item) {
        Instant now = clock.now();
        Instant since = effect.failingSince() == null ? now : effect.failingSince();
        if (!"stopped".equals(item.workflowStatus()) && !now.isBefore(since.plus(WorkLandSweep.FAILURE_BOUND))) { effects.move(effect, "refused", "publication_held_by_human"); return; }
        effects.backOff(effect, "land_merge_unconfirmed", new Recheck(since, now.plus(WorkLandSweep.RECHECK)));
    }

}
