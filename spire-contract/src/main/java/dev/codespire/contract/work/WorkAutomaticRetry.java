package dev.codespire.contract.work;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a work item that waits for a person may start by itself when its cause has changed (artyomsv/code-spire#754). One
 * table, for the pull request watch and for the item view. A change is a fact about the pull request, never a time, and one
 * mark in the history allows each kind once for one generation and one held head.
 */
public final class WorkAutomaticRetry {
    public static final String AUTOMATIC_RETRY = "AUTOMATIC_RETRY";

    /** A repair starts a build. Going on opens a land gate and builds nothing. */
    public enum Kind { REPAIR, CONTINUE }

    /** What changed since the hand-off. */
    public enum Change {
        NEW_CONFLICT("retry_new_conflict", Kind.REPAIR, "review"),
        REVIEW_PASSED("retry_review_passed", Kind.CONTINUE, "review"),
        LAND_STATUS("retry_land_status", Kind.REPAIR, "review"),
        LAND_CONFLICT("retry_land_conflict", Kind.REPAIR, "review"),
        LAND_CLEAR("retry_land_cause_gone", Kind.CONTINUE, "land");

        private final String reason;
        private final Kind kind;
        private final String phase;

        Change(String reason, Kind kind, String phase) {
            this.reason = reason;
            this.kind = kind;
            this.phase = phase;
        }

        public String reason() { return reason; }

        public Kind kind() { return kind; }
    }

    /**
     * How the round or the land fix of the hand-off ended.
     *
     * @param note why a fix stopped, or null
     * @param byPerson a person ended a run of it; the system's own cancel of a held build is none
     * @param claimsPush a run says that it pushed, though the pull request still holds the old head: somebody moved it back
     */
    public record Ended(String note, boolean byPerson, boolean claimsPush) {}

    /** What a hand-off reason allows. */
    private enum Rule {
        BOTH, BOTH_UNLESS_CANCELLED, BOTH_AFTER_A_FAILED_PUSH, CONTINUE_ONLY, NEVER;

        private Set<Kind> kinds(Ended ended) {
            Set<Kind> both = Set.of(Kind.REPAIR, Kind.CONTINUE);
            return switch (this) {
                case BOTH -> both;
                case BOTH_UNLESS_CANCELLED -> ended.byPerson() ? Set.of() : both;
                case BOTH_AFTER_A_FAILED_PUSH -> PUBLICATION_FAILED.equals(ended.note()) && !ended.byPerson() && !ended.claimsPush()
                        ? both : Set.of();
                case CONTINUE_ONLY -> Set.of(Kind.CONTINUE);
                case NEVER -> Set.of();
            };
        }
    }

    private static final String PUBLICATION_FAILED = "publication_failed";
    /** Every reason of {@code REVIEW_FIX_HANDOFF_REASONS} and {@code LAND_HANDOFF_REASONS}; a new one must be decided here. */
    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry("review_fix_checks_left", Rule.BOTH),
            Map.entry("review_fix_checks_unreported", Rule.BOTH),
            Map.entry("review_fix_checks_insufficient", Rule.BOTH),
            Map.entry("review_fix_checks_unlocated", Rule.BOTH),
            Map.entry("review_fix_checks_external", Rule.BOTH),
            Map.entry("review_fix_checks_rerun_refused", Rule.BOTH),
            Map.entry("review_fix_checks_not_restarted", Rule.BOTH),
            Map.entry("review_fix_conflict_left", Rule.BOTH),
            Map.entry("review_fix_merge_missing", Rule.BOTH),
            Map.entry("review_fix_already_made", Rule.BOTH),
            Map.entry("review_fix_conflict_already_tried", Rule.BOTH),
            Map.entry("review_fix_conflict_run_failed", Rule.BOTH_UNLESS_CANCELLED),
            Map.entry("review_fix_run_failed", Rule.BOTH_UNLESS_CANCELLED),
            Map.entry("review_fix_stopped", Rule.BOTH_AFTER_A_FAILED_PUSH),
            // The fixer called a blocking finding wrong, and a merge of the base does not answer that.
            Map.entry("review_fix_findings_left", Rule.CONTINUE_ONLY),
            Map.entry("review_fix_forge_refused", Rule.NEVER),
            Map.entry("review_fix_publication_failed", Rule.NEVER),
            Map.entry("review_fix_protected_paths", Rule.NEVER),
            Map.entry("review_fix_item_limit_reached", Rule.NEVER),
            Map.entry("review_fix_conflict_limit_reached", Rule.NEVER),
            Map.entry("review_fix_head_moved", Rule.NEVER),
            Map.entry("review_fix_manual_fix_pushed", Rule.NEVER),
            Map.entry("land_fix_run_failed", Rule.BOTH_UNLESS_CANCELLED),
            Map.entry("land_fix_stopped", Rule.BOTH_AFTER_A_FAILED_PUSH),
            Map.entry("land_fix_review_blocked", Rule.NEVER),
            Map.entry("land_fix_attempts_exhausted", Rule.NEVER),
            Map.entry("land_item_limit_reached", Rule.NEVER),
            // No fix led to these, so nothing of the item's own is repeated: a person asks land again.
            Map.entry("land_head_moved", Rule.NEVER),
            Map.entry("land_pr_draft", Rule.NEVER),
            Map.entry("land_merge_refused", Rule.NEVER),
            Map.entry("land_merge_method_not_allowed", Rule.NEVER),
            Map.entry("land_blocked", Rule.NEVER),
            Map.entry("land_checks_timeout", Rule.NEVER),
            Map.entry("land_checks_not_code", Rule.NEVER),
            Map.entry("land_account_unavailable", Rule.NEVER),
            Map.entry("land_read_failed", Rule.NEVER),
            Map.entry("land_policy_changed", Rule.NEVER));

    private WorkAutomaticRetry() {}

    /** Whether the table has a row for this hand-off reason. */
    static boolean decided(String reason) {
        return RULES.containsKey(reason);
    }

    /** Whether the item stands where the table applies: a land gate, a hand-off or a review with blockers left. */
    public static boolean waitsForPerson(WorkItemEvent item) {
        return landGate(item) || WorkReviewFixLifecycle.handedOver(item) || WorkItemLifecycle.landHandedOver(item) || blockersLeft(item);
    }

    /** Only a described status may interrupt this approval. A conflict alone still waits for the answer. */
    public static boolean landGate(WorkItemEvent item) {
        WorkGate gate = item.gate();
        WorkExecution execution = item.progress().execution();
        return "land".equals(item.phase()) && "waiting_approval".equals(item.workflowStatus())
                && "approval_required".equals(item.reason()) && gate != null && "OPEN".equals(gate.state())
                && "land".equals(gate.phase()) && gate.refusal() == null && gate.generation() == item.generation()
                && gate.policyRevision() == item.policyRevision() && gate.authority() != null
                && gate.authority().sameDecisionAuthority(item.authority())
                && execution != null && execution.pullRequest() != null && execution.reviewId() != null
                && execution.head().equals(gate.artifact());
    }

    /** What the item may start by itself as it stands. Empty for every state that the table does not name. */
    public static Set<Kind> allowed(WorkItemEvent item, Ended ended) {
        if (item.progress().usageUnknown()) return Set.of();
        if (landGate(item)) return ended.byPerson() ? Set.of() : Set.of(Kind.REPAIR);
        if (item.gate() != null && "OPEN".equals(item.gate().state())) return Set.of();
        if (WorkReviewFixLifecycle.handedOver(item) || WorkItemLifecycle.landHandedOver(item)) {
            Rule rule = RULES.get(item.reason());
            return rule == null ? Set.of() : rule.kinds(ended);
        }
        return blockersLeft(item) ? Set.of(Kind.REPAIR) : Set.of();
    }

    /** Not a hand-off: the findings had their round, and only a person's Recheck or Raise limits leads here. */
    private static boolean blockersLeft(WorkItemEvent item) {
        return "review".equals(item.phase()) && "active".equals(item.workflowStatus())
                && "review_blockers_open".equals(item.reason())
                && "auto".equals(item.policy().effective().get(WorkPolicy.Phase.REVIEW));
    }

    /**
     * The mark that used up this kind for the head.
     *
     * @param history the item's facts, oldest first; the last one names the generation
     */
    public static Optional<WorkItemEvent> used(List<WorkItemEvent> history, String head, Kind kind) {
        if (history.isEmpty()) return Optional.empty();
        long generation = history.getLast().generation();
        return history.stream().filter(event -> AUTOMATIC_RETRY.equals(event.milestone()) && event.generation() == generation
                && event.progress().execution() != null && event.progress().execution().head().equals(head)
                && kindOf(event.reason()) == kind).findFirst();
    }

    private static Kind kindOf(String reason) {
        for (Change change : Change.values()) if (change.reason().equals(reason)) return change.kind();
        return null;
    }

    /** The item with its mark. The execution stays, so the head is in the event. */
    public static WorkItemEvent marked(WorkItemEvent item, Change change) {
        if (item.progress().execution() == null)
            throw new IllegalStateException("Item " + item.workItemId() + " holds no delivered head, so it cannot be tried again");
        return item.decision(item.policyRevision(), item.authority(), item.policy(), change.phase,
                change == Change.LAND_STATUS ? "awaiting_input" : item.workflowStatus(),
                change.reason(), AUTOMATIC_RETRY,
                change == Change.LAND_STATUS ? WorkItemLifecycle.superseded(item.gate(), change.reason()) : item.gate(),
                change == Change.LAND_STATUS ? item.progress().reserve(false) : item.progress());
    }
}
