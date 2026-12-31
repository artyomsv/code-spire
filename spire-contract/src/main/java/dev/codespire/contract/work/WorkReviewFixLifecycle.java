package dev.codespire.contract.work;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The review fix loop's decisions (artyomsv/code-spire#623): with Review {@code auto}, a review that holds the item's pull
 * request rewinds the item to build on the same pull request, and a batch that cannot finish hands the item to the
 * operator at review. Pure, as {@link WorkItemLifecycle} is; the orchestrator appends each result under the item lock.
 */
public final class WorkReviewFixLifecycle {
    private WorkReviewFixLifecycle() {}

    /** A fresh delivery of the latest round resumes that request without another build. */
    public static final String PUSH_AGAIN = "review_fix_push_again";

    /** The fact a review fix starts with. */
    public static final String REVIEW_FIX_REQUESTED = "REVIEW_FIX_REQUESTED";
    /** The fact a review fix hands its item to the operator with. */
    public static final String REVIEW_FIX_HANDED = "REVIEW_FIX_HANDED";
    /** The fact Stop writes on an item a review fix handed over, or one a person took over during a fix. */
    public static final String REVIEW_FIX_STOPPED = "REVIEW_FIX_STOPPED";
    /**
     * Why a review fix handed its item to the operator. The item waits at review / awaiting_input with no gate, holding the
     * reviewed execution unless the fix's own head was published. Recheck observes the review again; Stop ends the item.
     */
    public static final Set<String> REVIEW_FIX_HANDOFF_REASONS = Set.of("review_fix_findings_left", "review_fix_run_failed",
            "review_fix_checks_left", "review_fix_checks_unreported", "review_fix_checks_insufficient", "review_fix_checks_unlocated", "review_fix_checks_external",
            "review_fix_checks_rerun_refused", "review_fix_checks_not_restarted", "review_fix_already_made", "review_fix_stopped", "review_fix_item_limit_reached", "review_fix_manual_fix_pushed", "review_fix_head_moved",
            "review_fix_conflict_left", "review_fix_conflict_run_failed", "review_fix_conflict_already_tried",
            "review_fix_conflict_limit_reached", "review_fix_forge_refused", "review_fix_publication_failed",
            "review_fix_protected_paths", "review_fix_merge_missing");
    /** What ends a review fix, beside the completed review of a later head and the next land gate. */
    public static final Set<String> REVIEW_FIX_ENDS = Set.of(WorkExternalClosure.TICKET_CLOSED, WorkItemStop.MILESTONE, REVIEW_FIX_HANDED, REVIEW_FIX_STOPPED, "LAND_FIX_REQUESTED",
            "WORK_ITEM_LANDED", "LAND_HANDED", "PULL_REQUEST_CLOSED", "READMITTED");
    /** The phases a fix's pushed head has reached once delivery completed: its execution stands on the published head. */
    private static final Set<String> PUBLISHED_PHASES = Set.of("review", "land");

    /**
     * The review of the delivered head holds the pull request and Review mode is {@code auto}: the item rewinds to build on
     * the same pull request, keeping its execution. The progress still names the review attempt, which is the batch's id.
     * Entering build is the caller's next decision, in {@link WorkItemLifecycle.EntryMode#REVIEW_FIX}.
     */
    public static WorkItemEvent requested(WorkItemEvent item) {
        if (!"review".equals(item.phase())) throw new IllegalStateException("Only a review can request a review fix, not " + item.phase());
        if (item.progress().execution() == null || item.progress().execution().pullRequest() == null)
            throw new IllegalStateException("Only a delivered pull request can be fixed");
        WorkProgress progress = "started".equals(item.progress().attemptState()) ? item.progress().finish(0, 0, 0) : item.progress().reserve(false);
        return item.decision(item.policyRevision(), item.authority(), item.policy(), "build", "awaiting_input", "review_fix_requested",
                REVIEW_FIX_REQUESTED, null, progress);
    }

    /** Whether {@code event} ends the review fix in progress before it. */
    public static boolean ends(WorkItemEvent event) {
        return WorkItemStop.rejected(event) || REVIEW_FIX_ENDS.contains(event.milestone())
                || "PHASE_COMPLETED".equals(event.milestone()) && "review".equals(event.phase())
                || "GATE_OPENED".equals(event.milestone()) && event.gate() != null && "land".equals(event.gate().phase());
    }

    /**
     * Whether the current generation's latest review fix has not ended yet: its build, verify, push and the review of the
     * pushed head belong to it. A verify gate inside it does not end it, nor does a takeover: the pull request is still open.
     */
    public static boolean inProgress(List<WorkItemEvent> history) {
        if (history.isEmpty()) return false;
        long generation = history.getLast().generation();
        boolean fixing = false;
        for (WorkItemEvent event : history) {
            if (event.generation() != generation) continue;
            if (REVIEW_FIX_REQUESTED.equals(event.milestone())
                    || "PHASE_STARTED".equals(event.milestone()) && "deliver".equals(event.phase())
                    && PUSH_AGAIN.equals(event.reason())) fixing = true;
            else if (ends(event)) fixing = false;
        }
        return fixing;
    }

    /**
     * The review fix hands its item to the operator, at review, on {@code kept}: the reviewed execution, or the fix's own
     * once it was published. A started attempt (the fix's build, or the review a limit stops) is finished.
     */
    public static WorkItemEvent handed(WorkItemEvent item, String reason, WorkExecution kept) {
        if (!REVIEW_FIX_HANDOFF_REASONS.contains(reason)) throw new IllegalArgumentException("Unknown review fix hand-off reason " + reason);
        if (kept == null || kept.pullRequest() == null) throw new IllegalStateException("A review fix hands over a delivered pull request");
        WorkProgress progress = ("started".equals(item.progress().attemptState()) ? item.progress().finish(0, 0, 0) : item.progress().reserve(false))
                .withExecution(kept);
        return item.decision(item.policyRevision(), item.authority(), item.policy(), "review", "awaiting_input", reason, REVIEW_FIX_HANDED, null, progress);
    }

    /**
     * Whether a review fix of this generation still holds its pull request open: from its request, through a hand-off and
     * a takeover after it, until the review of a later head clears it, the item leaves for land, the pull request ends, an
     * operator stops it or the item is readmitted. Readmission would open a second pull request beside it.
     */
    public static boolean holdsPullRequest(List<WorkItemEvent> history) {
        if (history.isEmpty()) return false;
        long generation = history.getLast().generation();
        boolean held = false;
        for (WorkItemEvent event : history) {
            if (event.generation() != generation) continue;
            if (REVIEW_FIX_REQUESTED.equals(event.milestone()) || REVIEW_FIX_HANDED.equals(event.milestone())) held = true;
            else if (ends(event)) held = false;
        }
        return held;
    }

    /** The current fix reached review through a completed delivery to its original pull request. */
    public static boolean publishedReview(List<WorkItemEvent> history) {
        if (!inProgress(history)) return false;
        WorkItemEvent item = history.getLast();
        WorkExecution current = item.progress().execution();
        if (!"suspended".equals(item.workflowStatus()) || !"review".equals(item.phase())
                || current == null || current.pullRequest() == null) return false;
        WorkExecution original = request(history).progress().execution();
        if (!current.pullRequest().equals(original.pullRequest()) || current.runId().equals(original.runId())) return false;
        for (WorkItemEvent event : history.reversed()) {
            if (REVIEW_FIX_REQUESTED.equals(event.milestone())) break;
            if ("deliver".equals(event.phase()) && "PHASE_COMPLETED".equals(event.milestone())) {
                WorkExecution delivered = event.progress().execution();
                return delivered != null && current.runId().equals(delivered.runId())
                        && current.pullRequest().equals(delivered.pullRequest());
            }
        }
        return false;
    }

    /** Only an interrupted build can reclaim the batch. A hand-off still needs Recheck or Stop. */
    public static boolean interruptedBuild(List<WorkItemEvent> history) {
        return inProgress(history) && "build".equals(history.getLast().phase())
                && "suspended".equals(history.getLast().workflowStatus());
    }

    /** Whether a review fix handed this item to the operator. */
    public static boolean handedOver(WorkItemEvent item) {
        return "review".equals(item.phase()) && "awaiting_input".equals(item.workflowStatus()) && REVIEW_FIX_HANDOFF_REASONS.contains(item.reason());
    }

    /**
     * The batch still owns its pull request, including during build, verification and delivery, so readmission stays
     * blocked. Stop may end it, and Continue may go on with an interrupted build or a published review.
     */
    public static boolean stoppable(WorkItemEvent item, List<WorkItemEvent> history) {
        return holdsPullRequest(history) && !Set.of("completed", "stopped", "retired").contains(item.workflowStatus());
    }

    /** Stop on a {@link #stoppable} item: it ends, and its pull request is left open as it is. */
    public static WorkItemEvent stoppedByOperator(WorkItemEvent item, List<WorkItemEvent> history) {
        if (!stoppable(item, history)) throw new IllegalStateException("Only an item a review fix handed over can stop it, not "
                + item.phase() + " / " + item.workflowStatus() + " / " + item.reason());
        return WorkItemLifecycle.state(item, "stopped", "review_fix_stopped_by_operator", REVIEW_FIX_STOPPED,
                WorkItemStop.invalidate(item.gate()), item.progress().reserve(false));
    }

    /** The latest review fix request of this generation, or null. */
    public static WorkItemEvent request(List<WorkItemEvent> history) {
        if (history.isEmpty()) return null;
        long generation = history.getLast().generation();
        for (WorkItemEvent event : history.reversed())
            if (event.generation() == generation && REVIEW_FIX_REQUESTED.equals(event.milestone())) return event;
        return null;
    }

    /**
     * A review fix that stopped before the review of its pushed head is handed to the operator: its pull request is still
     * open. Once the fix's head was published (the item reached review or land with it), the item keeps that execution, so
     * Recheck waits for the review of the head the pull request holds. A push its delivery confirmed counts as published
     * in any phase. Before that, it goes back to the reviewed execution the fix started from. Null when {@code stopped}
     * stops no review fix in progress.
     *
     * @param before the history {@code stopped} is appended to
     * @param pushed whether delivery confirmed the push of an execution; asked only for a stop of a fix in progress
     */
    public static WorkItemEvent stopped(List<WorkItemEvent> before, WorkItemEvent stopped, Predicate<WorkExecution> pushed) {
        if (!inProgress(before) || REVIEW_FIX_ENDS.contains(stopped.milestone())) return null;
        boolean stops = WorkItemLifecycle.FIX_STOP_STATUSES.contains(stopped.workflowStatus())
                || "awaiting_input".equals(stopped.workflowStatus()) && "run_usage_unknown".equals(stopped.reason());
        if (!stops) return null;
        WorkExecution current = stopped.progress().execution();
        boolean published = current != null && current.pullRequest() != null
                && (current.reviewId() != null || PUBLISHED_PHASES.contains(stopped.phase()) || pushed.test(current));
        WorkExecution kept = published ? current : request(before).progress().execution();
        return handed(WorkItemLifecycle.state(stopped, stopped.workflowStatus(), stopped.reason(), stopped.milestone(), stopped.gate(),
                stopped.progress()), "review_fix_stopped", kept);
    }
}
