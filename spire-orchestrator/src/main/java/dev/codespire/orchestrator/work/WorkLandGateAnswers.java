package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGateOpenings;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.orchestrator.factory.FixPermissionService;
import dev.codespire.orchestrator.work.WorkItemTransitions.Observation;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Evidence for an explicit land answer. The forge read precedes the registry and item locks. */
@ApplicationScoped
public class WorkLandGateAnswers {
    @Inject WorkLandReads reads;
    @Inject FixPermissionService permissions;
    @Inject WorkPhaseCapability capability;
    @Inject WorkItemTransitions transitions;

    record Evidence(int revision, boolean replacement, String failure, boolean reviewerAllowed) {}

    Evidence observe(List<EventEnvelope> history, Observation observed, ResolveGate command) {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        boolean replacement = WorkContinuedLand.replaced(history);
        if (!replacement && observed.evidence().failure() == null) {
            WorkGateEvidence evidence = new WorkGateEvidence(history, observed, transitions.select(observed, item));
            replacement = WorkGateEvidence.freshness(evidence.conflict(WorkGateEvidence.Decision.CONTINUE));
        }
        String failure = reads.answerFailure(item, observed.source(),
                new WorkLandReads.AnswerRequirements(WorkContinuedLand.continued(history), replacement));
        // Ticket and pull request reads can outlive the channel's permission measurement.
        boolean allowed = !replacement || command.channel() != ResolveGate.Channel.PR_REVIEW
                || permissions.authorizeApproval(item.repositoryId(), command.resolver()).allowed();
        return new Evidence(history.size(), replacement, failure, allowed);
    }

    /** Check both creation and approval of a replacement against the same reviewed execution. */
    Outcome refusal(Connection c, WorkGateAnswers.Locked answer, String conflict) throws SQLException {
        WorkItemEvent current = answer.current();
        Evidence evidence = answer.land();
        boolean continued = WorkContinuedLand.continued(answer.history());
        boolean replacement = conflict != null || WorkContinuedLand.replaced(answer.history());
        if (evidence == null || evidence.revision() != answer.history().size() || replacement != evidence.replacement())
            return new Outcome(409, "work_item_changed", current);
        if (conflict != null && answer.command().channel() == ResolveGate.Channel.PR_REVIEW && (answer.measured() == null || !evidence.reviewerAllowed()))
            return new Outcome(403, "approval_permission_required", current);
        if (replacement && !current.progress().reserved())
            return new Outcome(409, "land_ownership_unconfirmed", current);
        return refusal(c, current, answer.observed(), new WorkLandReads.AnswerRequirements(continued, replacement), evidence.failure());
    }

    Outcome refusal(Connection c, WorkItemEvent current, Observation observed, WorkLandReads.AnswerRequirements requirements,
                    String failure) throws SQLException {
        boolean replacement = requirements.replacement();
        boolean continued = requirements.continued();
        if (replacement && (!observed.source().enabled() || !bound(current)))
            return new Outcome(409, "land_ownership_unconfirmed", current);
        if (continued && !WorkLandReads.owned(current, observed.source()))
            return new Outcome(409, "land_ownership_unconfirmed", current);
        if (failure != null) return new Outcome("land_read_failed".equals(failure) ? 503 : 409, failure, current);
        if (!continued && !replacement) return null;
        if (WorkReadmission.mergeUnconfirmed(c, current))
            return new Outcome(409, "readmission_merge_unconfirmed", current);
        if (!reads.reviewed(c, current)) return new Outcome(409, "land_review_required", current);
        return capability.explicitLand(current) ? null : new Outcome(409, "land_capability_unavailable", current);
    }

    static WorkItemEvent replacement(WorkItemEvent checked, List<EventEnvelope> history, Instant now) {
        if (!WorkContinuedLand.authorized(checked.policy(), history))
            return WorkItemLifecycle.landHanded(checked, WorkLandSweep.LAND_POLICY_CHANGED);
        return WorkGateOpenings.approvalGate(checked, (WorkItemEvent) history.getLast().payload(),
                new WorkItemLifecycle.GateOpening(history.size(), now, UUID.randomUUID()));
    }

    // A failed repair may own control while the gate still names the original delivered build.
    static boolean bound(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        if (item.preparation() == null || execution == null || execution.pullRequest() == null
                || execution.landing() != null || execution.reviewId() == null) return false;
        WorkRunBinding build = execution.build();
        return build != null && item.workItemId().equals(build.workItemId()) && item.generation() == build.generation()
                && item.preparation().binding().equals(build.preparationBinding());
    }
}
