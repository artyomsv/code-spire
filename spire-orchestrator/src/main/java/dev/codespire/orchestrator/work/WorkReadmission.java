package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/** Why a readmission or a resume may not start a new generation of an item; each is read under the item lock. */
final class WorkReadmission {
    private WorkReadmission() {}

    /**
     * Why a readmission may not start a new generation of this item; null when it may. The order names the strongest
     * reason first: a merged pull request cannot be built again beside itself (spec §7.9), then anything that still holds
     * the delivered pull request open, then a merge whose outcome is not recorded yet.
     */
    static WorkItemTransitions.Outcome readmitRefusal(Connection c, List<EventEnvelope> history, WorkItemEvent item) throws SQLException {
        // External completion requires a fresh, confirmed open ticket before re-admission.
        if (WorkItemLifecycle.EXTERNAL_CLOSURE.equals(item.reason())) return refused("readmission_unavailable", item);
        if (WorkItemStore.retired(history)) return refused("readmission_unavailable", item);
        WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
        if (Set.of("active", "waiting_approval", "retired", "suspended").contains(item.workflowStatus()))
            return refused("readmission_unavailable", item);
        if (WorkRestartClosure.pending(c, item.workItemId()) != null) return refused("restart_close_pending", item);
        if (landed(history, item)) return refused("readmission_landed", item);
        // Waiting at land for any reason, a hand-off, a land that cannot merge here or one switched off, leaves the
        // delivered pull request open: a close stops the item, so only a stopped or failed land may build again (A8).
        if ("land".equals(item.phase()) && Set.of("awaiting_input", "capability_unavailable", "not_eligible").contains(item.workflowStatus()))
            return refused("readmission_land_pending", item);
        // A land fix waiting for a person still has its pull request open; readmit would build a second one beside it.
        if (mode == WorkItemLifecycle.EntryMode.LAND_FIX) return refused("readmission_land_pending", item);
        if (reviewFixOpen(history, item)) return refused("readmission_review_fix_pending", item);
        if (publicationUnconfirmed(c, item)) return refused("readmission_publication_unconfirmed", item);
        if (mergeUnconfirmed(c, item)) return refused("readmission_merge_unconfirmed", item);
        return null;
    }

    /**
     * Why a suspended item may not resume; null when it may. A merged pull request
     * refuses it as readmission does (spec §7.9), and a review hold permits its own build retry or published review.
     */
    static WorkItemTransitions.Outcome resumeRefusal(Connection c, List<EventEnvelope> history, WorkItemEvent item, ResumeOptions.Choice choice) throws SQLException {
        if (WorkItemStore.retired(history)) return refused("readmission_unavailable", item);
        if (landed(history, item)) return refused("readmission_landed", item);
        var facts = WorkItemTransitions.facts(history);
        if (reviewFixOpen(history, item) && (choice != ResumeOptions.Choice.CONTINUE
                || !WorkReviewFixLifecycle.interruptedBuild(facts) && !WorkReviewFixLifecycle.publishedReview(facts)))
            return refused("readmission_review_fix_pending", item);
        if (publicationUnconfirmed(c, item)) return refused("readmission_publication_unconfirmed", item);
        if (mergeUnconfirmed(c, item)) return refused("readmission_merge_unconfirmed", item);
        return null;
    }

    /** A review fix, running, taken over or handed over, still has its pull request open: Recheck or Stop, never a second one. */
    private static boolean reviewFixOpen(List<EventEnvelope> history, WorkItemEvent item) {
        return WorkReviewFixLifecycle.holdsPullRequest(WorkItemTransitions.facts(history));
    }

    private static WorkItemTransitions.Outcome refused(String reason, WorkItemEvent item) {
        return new WorkItemTransitions.Outcome(409, reason, item);
    }

    static boolean landed(List<EventEnvelope> history, WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        return execution != null && execution.pullRequest() != null
                && WorkItemLifecycle.landedIn(WorkItemTransitions.facts(history), item.generation(), execution.pullRequest().number());
    }

    static boolean publicationUnconfirmed(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM work_delivery_effect WHERE work_item_id=? AND generation=? AND state IN ('publishing','proposing')")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /**
     * Whether this generation sent a merge whose outcome is not recorded yet (M4 land, review of slice 4). The land
     * effect records it only within this generation, so a resume or readmit now would leave a merge GitHub finished
     * unrecorded and build the merged work again beside it (spec §7.9). It clears once the effect records the merge
     * (then readmission_landed refuses) or proves none happened.
     */
    static boolean mergeUnconfirmed(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM work_land_effect WHERE work_item_id=? AND generation=? AND state IN ('merging','uncertain','merged','cleaning')"
                        + " UNION ALL SELECT 1 FROM work_land_observation WHERE work_item_id=? AND generation=?")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, item.workItemId());
            ps.setLong(4, item.generation());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
