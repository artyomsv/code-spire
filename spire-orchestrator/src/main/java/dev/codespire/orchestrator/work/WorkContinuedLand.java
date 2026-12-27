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

    /**
     * Whether an approval of this land must name its gate and head. A head that nobody verified is a person's commit that
     * Continue took over, in review too: every head the factory delivers was verified, or its missing checks were accepted.
     */
    static boolean mustName(List<EventEnvelope> history) {
        return continued(history) || !WorkLandReads.verified((WorkItemEvent) history.getLast().payload());
    }

    static WorkItemEvent enterContinued(WorkItemEvent item, List<EventEnvelope> history, boolean approved,
                                        java.time.Instant now, boolean available) {
        WorkItemEvent previous = (WorkItemEvent) history.getLast().payload();
        return WorkItemLifecycle.enter(item, previous, history.size(), approved, now, available, UUID.randomUUID(),
                WorkItemLifecycle.EntryMode.CONTINUED_LAND);
    }
}
