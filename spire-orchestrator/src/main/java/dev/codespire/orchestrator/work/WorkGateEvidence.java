package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkProgress;
import java.util.List;
import java.util.Objects;

/** Compare a waiting decision with its opening snapshot, even after a scan replaced the item's selection. */
record WorkGateEvidence(List<EventEnvelope> history, WorkItemTransitions.Observation observed, WorkPolicy.Selection live) {
    static final String ARTIFACTS = "artifacts_changed_requires_new_decision";
    private static final String ITEM = "item_changed_requires_new_decision";

    String conflict() {
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        WorkGate gate = current.gate();
        WorkItemEvent opened = opening(gate);
        if (opened == null) return ITEM;
        if (gate.generation() != current.generation()) return "generation_changed_requires_new_decision";
        if (!gate.phase().equals(current.phase())) return "phase_changed_requires_new_decision";
        if (observed.artifacts().failure() != null || !Objects.equals(gate.artifact(), WorkGate.artifactOf(current))
                || !Objects.equals(opened.preparation(), current.preparation())
                || !Objects.equals(observed.preparation(), current.preparation())) return ARTIFACTS;
        if (gate.policyRevision() != observed.policy().revision() || gate.policyRevision() != current.policyRevision())
            return "policy_changed_requires_new_decision";
        if (!gate.authority().sameDecisionAuthority(WorkItemTransitions.authority(observed.source()))
                || !gate.authority().sameDecisionAuthority(current.authority())) return "authority_changed_requires_new_decision";
        if (current.policy() == null) return ITEM;
        if (!opened.policy().applied().equals(current.policy().applied()) || !opened.policy().applied().equals(live.applied()))
            return "labels_changed_requires_new_decision";
        return sameDecision(opened, current) ? null : ITEM;
    }

    /** Gate revisions count events, while envelope sequences start at zero. A clamp can precede the opening. */
    private WorkItemEvent opening(WorkGate gate) {
        if (gate.itemRevision() < 1 || gate.itemRevision() > history.size()) return null;
        int index = (int) gate.itemRevision() - 1;
        EventEnvelope event = history.get(index);
        if (event.sequence() != index || !(event.payload() instanceof WorkItemEvent item)) return null;
        if (!"GATE_OPENED".equals(item.milestone()) && !"LAND_RETRY_REQUESTED".equals(item.milestone())) return null;
        if (!gate.equals(item.gate()) || !"waiting_approval".equals(item.workflowStatus())
                || gate.generation() != item.generation() || !Objects.equals(gate.phase(), item.phase())
                || gate.policyRevision() != item.policyRevision() || item.policy() == null
                || item.authority() == null || !item.authority().equals(gate.authority())
                || !Objects.equals(gate.artifact(), WorkGate.artifactOf(item))) return null;
        return item;
    }

    private static boolean sameDecision(WorkItemEvent opened, WorkItemEvent current) {
        return opened.workItemId().equals(current.workItemId()) && opened.sourceId().equals(current.sourceId())
                && opened.repositoryId().equals(current.repositoryId()) && opened.issue().ref().equals(current.issue().ref())
                && opened.workflowStatus().equals(current.workflowStatus()) && Objects.equals(opened.reason(), current.reason())
                && Objects.equals(opened.draft(), current.draft()) && Objects.equals(opened.steps(), current.steps())
                && Objects.equals(opened.admittedProfile(), current.admittedProfile())
                && opened.admittedModes().equals(current.admittedModes()) && opened.admittedLimits().equals(current.admittedLimits())
                && sameAttempt(opened.progress(), current.progress());
    }

    /** Late usage accounting may add spend without changing the attempt or its build, head and verification. */
    private static boolean sameAttempt(WorkProgress opened, WorkProgress current) {
        return opened.steps() == current.steps() && Objects.equals(opened.attemptId(), current.attemptId())
                && Objects.equals(opened.attemptPhase(), current.attemptPhase())
                && Objects.equals(opened.attemptState(), current.attemptState())
                && Objects.equals(opened.execution(), current.execution());
    }
}
