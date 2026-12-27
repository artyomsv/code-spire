package dev.codespire.contract.work;

import java.util.Set;

/** An explicit operator decision ends this generation even during a fix. */
public final class WorkItemStop {
    public static final String MILESTONE = "WORK_ITEM_STOPPED";
    public static final Set<String> COMMANDS = Set.of(MILESTONE, "LAND_STOPPED", WorkReviewFixLifecycle.REVIEW_FIX_STOPPED);

    private WorkItemStop() {}

    public static boolean rejected(WorkItemEvent item) {
        return "GATE_RESOLVED".equals(item.milestone()) && "stopped".equals(item.workflowStatus())
                && item.gate() != null && item.gate().refusal() == null && "REJECTED".equals(item.gate().state());
    }

    /** Remains true after late usage or an observation changes the latest milestone. */
    public static boolean byOperator(WorkItemEvent item) {
        return "stopped".equals(item.workflowStatus()) && ("work_item_stopped_by_operator".equals(item.reason())
                || "gate_rejected".equals(item.reason()) || "verify_stopped_by_operator".equals(item.reason())
                || "land_stopped_by_operator".equals(item.reason()) || "review_fix_stopped_by_operator".equals(item.reason()));
    }

    public static WorkItemEvent ordinary(WorkItemEvent item) {
        return WorkItemLifecycle.state(item, "stopped", "work_item_stopped_by_operator", MILESTONE,
                invalidate(item.gate()), item.progress().reserve(false));
    }

    /** A land gate or an unfinished fix keeps the current execution for inspection and late usage. */
    public static WorkItemEvent land(WorkItemEvent item) {
        return WorkItemLifecycle.state(item, "stopped", "land_stopped_by_operator", "LAND_STOPPED",
                invalidate(item.gate()), item.progress().reserve(false));
    }

    static WorkGate invalidate(WorkGate gate) {
        if (gate != null && "OPEN".equals(gate.state()))
            return gate.resolve("SUPERSEDED", null, "system", "work_item_stopped", null);
        return gate;
    }
}
