package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import java.util.List;
import java.util.UUID;

/** Explicit land decisions after a takeover. */
final class WorkContinuedLand {
    private WorkContinuedLand() {}

    static boolean authorized(WorkPolicy.Selection selection, List<EventEnvelope> history) {
        if (selection.selected() == null) return false;
        String mode = selection.effective().get(WorkPolicy.Phase.LAND);
        return "approve".equals(mode) || "auto_if_green".equals(mode) && continued(history);
    }

    /** Keep the explicit decision through review, fixes, retries and restarts in this generation. */
    static boolean continued(List<EventEnvelope> history) {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        long generation = facts.getLast().generation();
        boolean resumed = false;
        for (WorkItemEvent event : facts.reversed()) {
            if (event.generation() != generation) break;
            if ("OPERATOR_RESUMED".equals(event.milestone()) && "resume_continue".equals(event.reason())) resumed = true;
            if (resumed && "HUMAN_TAKEOVER".equals(event.milestone()) && "land".equals(event.phase())) return true;
        }
        return false;
    }

    /** A head-only approval can predate a replacement, even after another Retry land on that head. */
    static boolean hasReplacement(List<EventEnvelope> history) {
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        if (current.gate() == null) return false;
        for (EventEnvelope envelope : history.reversed()) {
            WorkItemEvent item = (WorkItemEvent) envelope.payload();
            if (item.generation() != current.generation()) break;
            if (WorkGateEvidence.GATE_SUPERSEDED.equals(item.milestone()) && WorkGateEvidence.isFreshnessConflict(item.reason())
                    && item.gate() != null && "land".equals(item.gate().phase())
                    && "SUPERSEDED".equals(item.gate().state())
                    && java.util.Objects.equals(item.gate().artifact(), current.gate().artifact())) return true;
        }
        return false;
    }

    static boolean isExplicitAnswerRequired(List<EventEnvelope> history) {
        return continued(history) || hasReplacement(history);
    }

    /**
     * Whether an approval of this land must name its gate and head. A head that nobody verified is a person's commit that
     * Continue took over, in review too: every head the factory delivers was verified, or its missing checks were accepted.
     */
    static boolean mustName(List<EventEnvelope> history) {
        return isExplicitAnswerRequired(history) || !WorkLandReads.verified((WorkItemEvent) history.getLast().payload());
    }

    static WorkItemEvent enterContinued(WorkItemEvent item, List<EventEnvelope> history, boolean approved,
                                        java.time.Instant now, boolean available) {
        WorkItemEvent previous = (WorkItemEvent) history.getLast().payload();
        return WorkItemLifecycle.enter(item, previous, history.size(), approved, now, available, UUID.randomUUID(),
                WorkItemLifecycle.EntryMode.CONTINUED_LAND);
    }
}
