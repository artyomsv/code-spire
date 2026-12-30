package dev.codespire.contract.work;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import static dev.codespire.contract.work.WorkItemLifecycle.*;

/** A confirmed external close preserves earlier work without claiming a delivery. */
public final class WorkExternalClosure {
    private WorkExternalClosure() {}
    public static final String TICKET_CLOSED = "TICKET_CLOSED_EXTERNALLY";
    public static final String EXTERNAL_CLOSURE = "ticket_closed_externally";

    public static boolean completed(WorkItemEvent item) {
        return item != null && EXTERNAL_CLOSURE.equals(item.reason());
    }

    private static final Set<String> CLOSABLE = Set.of(
            "awaiting_input", "waiting_approval", "suspended", "stopped", "failed", "capability_unavailable");

    /** The caller has confirmed the ticket and checked for outstanding work under the item lock. */
    public static Optional<WorkItemEvent> decide(List<WorkItemEvent> history) {
        WorkItemEvent item = fold(history);
        if (item == null || !CLOSABLE.contains(item.workflowStatus())) return Optional.empty();
        for (WorkItemEvent fact : history) {
            if ("WORK_ITEM_RETIRED".equals(fact.milestone()) || "retired".equals(fact.workflowStatus())
                    || "WORK_ITEM_LANDED".equals(fact.milestone())
                    || fact.progress().execution() != null && fact.progress().execution().landing() != null
                    || fact.generation() == item.generation() && "completed".equals(fact.workflowStatus()))
                return Optional.empty();
        }
        return Optional.of(state(item, "completed", EXTERNAL_CLOSURE, TICKET_CLOSED, null,
                item.progress().reserve(false)));
    }
}
