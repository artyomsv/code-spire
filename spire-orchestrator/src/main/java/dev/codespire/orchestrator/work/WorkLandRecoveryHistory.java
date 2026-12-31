package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkProgress;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Proof of the old transition from a reserved approval to a stopped, released supersession. */
final class WorkLandRecoveryHistory {
    private WorkLandRecoveryHistory() {}

    private static final Set<String> PASSIVE = Set.of("POLICY_OBSERVED", "POLICY_CLAMPED",
            "LATE_DRAFT_RESULT", "LATE_BUILD_RESULT", "LATE_VERIFY_RESULT");

    /** Return the history ending just before supersession, or no evidence. */
    static List<EventEnvelope> waiting(List<EventEnvelope> history) {
        if (history.isEmpty()) return List.of();
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        WorkGate closed = current.gate();
        if (!"land".equals(current.phase()) || !"stopped".equals(current.workflowStatus())
                || !WorkGateEvidence.isFreshnessConflict(current.reason()) || closed == null || !"SUPERSEDED".equals(closed.state())
                || closed.generation() != current.generation() || closed.itemRevision() < 1 || closed.itemRevision() >= history.size()
                || closed.resolver() == null || closed.resolver().isBlank() || closed.answerKey() == null || closed.answerKey().isBlank()
                || closed.channel() == null || !Set.of("dashboard", "tracker", "pr_review").contains(closed.channel())) return List.of();

        if (WorkItemStore.retired(history)) return List.of();
        int start = (int) closed.itemRevision() - 1;
        if (!current.workItemId().equals(history.get(start).streamId())) return List.of();
        WorkItemEvent opening = (WorkItemEvent) history.get(start).payload();
        WorkGate open = opening.gate();
        if (open == null || open.id() == null || !"OPEN".equals(open.state()) || open.version() != 1
                || !"land".equals(open.phase()) || open.refusal() != null || open.artifact() == null || open.artifact().isBlank()
                || open.openedAt() == null || open.expiresAt() == null || !open.expiresAt().isAfter(open.openedAt())
                || open.resolver() != null || open.answerKey() != null || open.channel() != null || open.note() != null
                || !open.resolve("SUPERSEDED", closed.resolver(), closed.channel(), closed.answerKey(), closed.note()).equals(closed)
                || WorkGateEvidence.opening(history, open) == null || !"approval_required".equals(opening.reason())
                || !opening.progress().reserved() || !WorkLandGateAnswers.isBound(opening)) return List.of();

        return walk(history, opening, current);
    }

    private static List<EventEnvelope> walk(List<EventEnvelope> history, WorkItemEvent opening, WorkItemEvent current) {
        WorkGate closed = current.gate();
        int stop = -1;
        WorkItemEvent previous = opening;
        for (int i = (int) closed.itemRevision(); i < history.size(); i++) {
            EventEnvelope event = history.get(i);
            if (event.sequence() != i || !current.workItemId().equals(event.streamId())) return List.of();
            WorkItemEvent next = (WorkItemEvent) event.payload();
            if (stop < 0 && WorkGateEvidence.GATE_SUPERSEDED.equals(next.milestone())) {
                WorkItemEvent expected = WorkItemLifecycle.state(previous, "stopped", current.reason(),
                        WorkGateEvidence.GATE_SUPERSEDED, closed, previous.progress().reserve(false));
                if (!expected.equals(next)) return List.of();
                stop = i;
            } else if (!isPassive(previous, next)) return List.of();
            previous = next;
        }
        return stop < 0 || WorkReadmission.landed(history, current) ? List.of() : history.subList(0, stop);
    }

    /** Scans can refresh the policy and late results can add usage, without changing the work. */
    private static boolean isPassive(WorkItemEvent previous, WorkItemEvent next) {
        if (next.milestone() == null || !PASSIVE.contains(next.milestone()) || next.authority() == null || next.policy() == null)
            return false;
        WorkProgress before = previous.progress();
        WorkProgress after = next.progress();
        if (after.wallSeconds() < before.wallSeconds() || after.costMillicents() < before.costMillicents()
                || after.calls() < before.calls() || before.usageUnknown() && !after.usageUnknown()) return false;
        return before.reserved() == after.reserved() && before.runs() == after.runs() && before.repairs() == after.repairs()
                && Objects.equals(before.startedAt(), after.startedAt()) && WorkGateEvidence.isSameAttempt(before, after)
                && previous.decision(next.policyRevision(), next.authority(), next.policy(), previous.phase(),
                        previous.workflowStatus(), previous.reason(), next.milestone(), previous.gate(), after).equals(next);
    }
}
