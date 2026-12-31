package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkProgress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Compare a waiting decision with its opening snapshot, even after a scan replaced the item's selection. */
record WorkGateEvidence(List<EventEnvelope> history, WorkItemTransitions.Observation observed, WorkPolicy.Selection live) {
    static final String GATE_OPENED = "GATE_OPENED";
    static final String GATE_SUPERSEDED = "GATE_SUPERSEDED";
    static final String REFRESH_UNAVAILABLE = "land_refresh_unavailable";
    static final String ARTIFACTS = "artifacts_changed_requires_new_decision";
    private static final String ITEM = "item_changed_requires_new_decision";
    private static final String POLICY = "policy_changed_requires_new_decision";
    private static final String AUTHORITY = "authority_changed_requires_new_decision";
    private static final String LABELS = "labels_changed_requires_new_decision";

    enum Decision { CONTINUE, REJECT }

    static boolean canRefresh(WorkGate gate) {
        return "land".equals(gate.phase()) && "OPEN".equals(gate.state());
    }

    WorkItemTransitions.Outcome refreshRefusal(String conflict) {
        if (isFreshnessConflict(conflict)) return null;
        String reason = conflict == null ? REFRESH_UNAVAILABLE : conflict;
        String detail = ARTIFACTS.equals(conflict) ? observed.artifacts().detail() : null;
        return new WorkItemTransitions.Outcome(409, reason, detail, (WorkItemEvent) history.getLast().payload());
    }

    record Live(WorkPolicyRegistry.Policy policy, WorkSourceRegistry.Source source, WorkPolicy.Selection selection) {}

    String conflict(Decision decision) {
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        WorkGate gate = current.gate();
        WorkItemEvent opened = opening(history, gate);
        if (opened == null) return ITEM;
        if (gate.generation() != current.generation()) return "generation_changed_requires_new_decision";
        if (!gate.phase().equals(current.phase())) return "phase_changed_requires_new_decision";
        if (observed.artifacts().failure() != null || !Objects.equals(gate.artifact(), WorkGate.artifactOf(current))
                || !Objects.equals(opened.preparation(), current.preparation())
                || !Objects.equals(observed.preparation(), current.preparation())) return ARTIFACTS;
        if (current.policy() == null || !sameDecision(opened, current)
                || !current.sourceId().equals(observed.source().id())
                || !current.repositoryId().equals(observed.source().repositoryId())
                || !current.issue().ref().equals(observed.evidence().issue().ref())) return ITEM;
        if (decision == Decision.REJECT) return null;
        if (current.authority() == null) return ITEM;
        return changes(opened, current, new Live(observed.policy(), observed.source(), live)).stream().findFirst().orElse(null);
    }

    /** Keep answer precedence while reporting every known difference, even during a partial outage. */
    static List<String> changes(WorkItemEvent opened, WorkItemEvent current, Live inputs) {
        WorkPolicyRegistry.Policy policy = inputs.policy();
        WorkSourceRegistry.Source source = inputs.source();
        WorkPolicy.Selection live = inputs.selection();
        WorkGate gate = opened.gate();
        List<String> reasons = new ArrayList<>();
        if (gate.policyRevision() != current.policyRevision()
                || policy != null && gate.policyRevision() != policy.revision()) reasons.add(POLICY);
        if (current.authority() != null && !gate.authority().sameDecisionAuthority(current.authority())
                || source != null && !gate.authority().sameDecisionAuthority(WorkItemTransitions.authority(source)))
            reasons.add(AUTHORITY);
        List<WorkPolicy.AppliedLabel> applied = opened.policy().applied();
        if (current.policy() != null && !applied.equals(current.policy().applied())
                || live != null && !applied.equals(live.applied())) reasons.add(LABELS);
        return List.copyOf(reasons);
    }

    /** Only freshness conflicts can reach replacement, after every binding check passed. */
    static boolean isFreshnessConflict(String conflict) {
        return POLICY.equals(conflict) || AUTHORITY.equals(conflict) || LABELS.equals(conflict);
    }

    boolean canReauthorizeVerify(String conflict) {
        if (!isFreshnessConflict(conflict)) return false;
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        return "verify".equals(current.phase()) && WorkItemLifecycle.VERIFY_RESULT_REASONS.contains(current.reason())
                && current.preparation() != null
                && live.selected() != null && !"off".equals(live.effective().getOrDefault(WorkPolicy.Phase.VERIFY, "off"));
    }

    /** Gate revisions count events, while envelope sequences start at zero. A clamp can precede the opening. */
    static WorkItemEvent opening(List<EventEnvelope> history, WorkGate gate) {
        if (gate.itemRevision() < 1 || gate.itemRevision() > history.size()) return null;
        int index = (int) gate.itemRevision() - 1;
        EventEnvelope event = history.get(index);
        if (event.sequence() != index || !(event.payload() instanceof WorkItemEvent item)) return null;
        if (!GATE_OPENED.equals(item.milestone()) && !"LAND_RETRY_REQUESTED".equals(item.milestone())) return null;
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
                && isSameAttempt(opened.progress(), current.progress());
    }

    /** Late usage accounting may add spend without changing the attempt or its build, head and verification. */
    static boolean isSameAttempt(WorkProgress opened, WorkProgress current) {
        return opened.steps() == current.steps() && Objects.equals(opened.attemptId(), current.attemptId())
                && Objects.equals(opened.attemptPhase(), current.attemptPhase())
                && Objects.equals(opened.attemptState(), current.attemptState())
                && Objects.equals(opened.execution(), current.execution());
    }
}
