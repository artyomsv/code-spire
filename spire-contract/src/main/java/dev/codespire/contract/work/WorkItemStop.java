package dev.codespire.contract.work;

import java.util.Set;

/** An explicit operator decision ends this generation even during a fix. */
public final class WorkItemStop {
    public static final String MILESTONE = "WORK_ITEM_STOPPED";
    public static final Set<String> COMMANDS = Set.of(MILESTONE, "LAND_STOPPED", WorkReviewFixLifecycle.REVIEW_FIX_STOPPED);

    private WorkItemStop() {}

    public static WorkItemEvent ordinary(WorkItemEvent item) {
        return WorkItemLifecycle.state(item, "stopped", "work_item_stopped_by_operator", MILESTONE,
                invalidate(item.gate()), item.progress().reserve(false));
    }

    static WorkGate invalidate(WorkGate gate) {
        if (gate != null && "OPEN".equals(gate.state()))
            return gate.resolve("SUPERSEDED", null, "system", "work_item_stopped", null);
        return gate;
    }
}
