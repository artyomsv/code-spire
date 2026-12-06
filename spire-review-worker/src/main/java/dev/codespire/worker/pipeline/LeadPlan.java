package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.llm.AgentPlan;

import java.util.List;
import java.util.Optional;

/**
 * The lead {@code GenerateReview}'s plan (review agents, increment 2, Decision 2): after the reconcile, the agents that
 * run separately are planned from the depth and the capped context, and the lead makes no review call of its own. A plan
 * where nothing runs alone is today's review, byte for byte, so it yields nothing here. Pure: the plan is deterministic
 * in (depth, capped context), so a redelivered lead yields an equal event.
 */
final class LeadPlan {

    private LeadPlan() {
    }

    /** The plan to announce, or empty when every agent runs in the one call (today's path). */
    static Optional<AgentsPlanned> of(GenerateReview command, List<ContextItem> cappedContext,
                                      ReconcileCall.ReconcileOutcome reconcile) {
        if (!command.agents().separateRuns()) {
            // An orchestrator from before separate runs would drop the plan: every agent runs in the one call.
            return Optional.empty();
        }
        AgentPlan plan = AgentPlan.forApi(command.agents().depth(), cappedContext);
        if (!plan.fansOut()) {
            return Optional.empty();
        }
        return Optional.of(new AgentsPlanned(command.reviewId(), command.prId(), command.commit(),
                command.agents().run(), plan.separate(), plan.hasCombined(),
                reconcile == null ? List.of() : reconcile.verdicts(), reconcile == null ? null : reconcile.usage(),
                command.contextRef(), command.agents()));
    }
}
