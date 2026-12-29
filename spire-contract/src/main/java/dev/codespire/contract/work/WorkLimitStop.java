package dev.codespire.contract.work;

import java.util.List;
import java.util.Set;

/**
 * Whether an item waits because it used up a limit of its policy, and what raising the limits would continue
 * (artyomsv/code-spire#755). The one answer for the item view and the command.
 *
 * @param limit the limit reached now, named as the policy names it; null when the limits allow the item to go on again
 */
public record WorkLimitStop(Kind kind, String limit) {
    /** What the raise continues: the same phase, a new review, a Recheck of the checks left, or a new land decision. */
    public enum Kind { PHASE, REVIEW, CHECKS, LAND }

    private static final String CAP_REACHED = "policy_cap_reached";
    /**
     * Why a fix stopped at a limit. A profile save refuses a fix that waits for a slot, and its run is already counted,
     * so {@code policy_changed_before_dispatch} is one too.
     */
    public static final Set<String> FIX_STOPS = Set.of(CAP_REACHED, "policy_changed_before_dispatch");
    private static final Set<String> REVIEW_LIMITS = Set.of("review_fix_item_limit_reached", "review_fix_conflict_limit_reached");
    private static final Set<String> HAND_OFFS = Set.of(WorkReviewFixLifecycle.REVIEW_FIX_HANDED, "LAND_HANDED");

    /** Whether {@code reason} says that a review was handed over at a limit. For it {@link #of} needs the newest fact alone. */
    public static boolean isReviewLimit(String reason) {
        return reason != null && REVIEW_LIMITS.contains(reason);
    }

    /**
     * @param history the item's facts, oldest first; the last is the item as it stands
     * @param checksRecheck whether a Recheck may repair the checks that were left
     * @return null when the item is not stopped at a limit
     */
    public static WorkLimitStop of(List<WorkItemEvent> history, boolean checksRecheck) {
        if (history.isEmpty()) return null;
        WorkItemEvent item = history.getLast();
        if (item.progress().usageUnknown() || item.gate() != null && "OPEN".equals(item.gate().state())) return null;
        if (checksRecheck) return whenReached(Kind.CHECKS, history);
        if (WorkReviewFixLifecycle.handedOver(item)) {
            if (REVIEW_LIMITS.contains(item.reason())) return stop(Kind.REVIEW, history);
            return "review_fix_stopped".equals(item.reason()) && fixStoppedAtLimit(history) ? whenReached(Kind.REVIEW, history) : null;
        }
        if (WorkItemLifecycle.landHandedOver(item)) {
            if ("land_item_limit_reached".equals(item.reason())) return stop(Kind.LAND, history);
            return "land_fix_stopped".equals(item.reason()) && fixStoppedAtLimit(history) ? whenReached(Kind.LAND, history) : null;
        }
        return "stopped".equals(item.workflowStatus()) && CAP_REACHED.equals(item.reason()) ? stop(Kind.PHASE, history) : null;
    }

    /**
     * The first limit that would still refuse {@code item} under its own policy and grants, or null when it may go on.
     *
     * @param isRepair {@link #beforeRepair}
     */
    public static String reached(WorkItemEvent item, boolean isRepair) {
        return isRepair ? item.repairLimitReached() : item.progress().limitReached(item.policy().limits(), item.phase());
    }

    /**
     * Whether a repair of the pull request comes next, and so whether granted builds are repairs: after every stop but a
     * phase's own, and after that one while a review fix holds the pull request.
     */
    public boolean beforeRepair(List<WorkItemEvent> history) {
        return kind != Kind.PHASE || WorkReviewFixLifecycle.holdsPullRequest(history);
    }

    private static WorkLimitStop stop(Kind kind, List<WorkItemEvent> history) {
        return new WorkLimitStop(kind, reached(history.getLast(), new WorkLimitStop(kind, null).beforeRepair(history)));
    }

    private static WorkLimitStop whenReached(Kind kind, List<WorkItemEvent> history) {
        WorkLimitStop stop = stop(kind, history);
        return stop.limit() == null ? null : stop;
    }

    /** Whether the fix that the latest hand-off of this generation ended had stopped at a limit, not by a person. */
    private static boolean fixStoppedAtLimit(List<WorkItemEvent> history) {
        long generation = history.getLast().generation();
        int index = history.size() - 1;
        while (index >= 0 && !(history.get(index).generation() == generation && HAND_OFFS.contains(history.get(index).milestone()))) index--;
        index--;
        while (index >= 0 && "POLICY_CLAMPED".equals(history.get(index).milestone())) index--;
        if (index < 0) return false;
        WorkItemEvent before = history.get(index);
        return before.generation() == generation && "stopped".equals(before.workflowStatus()) && FIX_STOPS.contains(before.reason());
    }
}
