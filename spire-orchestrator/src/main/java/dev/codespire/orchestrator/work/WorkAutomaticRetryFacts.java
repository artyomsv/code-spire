package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Ended;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.factory.LandSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the database says about an automatic try (artyomsv/code-spire#754): every guard but the live head and the draft,
 * which only the forge knows. The pull request watch and the item view read it here, so the page says what the watch does.
 */
@ApplicationScoped
class WorkAutomaticRetryFacts {
    /** Runs of the round or the land fix {@code f}: a run counts for it when it started since. */
    private static final String RUNS_OF_F =
            " FROM factory_run r WHERE r.work_item_id=f.work_item_id AND r.kind<>'FIX' AND r.started_at>=f.created_at";
    /**
     * The system cancels a run too: a hand-off holds each parked build, and the run worker ends it. So a cancelled run is a
     * person's only when it was asked for in run_cancel, or when it was stopped before its work was ready.
     */
    private static final String HOW_IT_ENDED = "SELECT f.reason,f.note, EXISTS (SELECT 1" + RUNS_OF_F
            + " AND (r.status='cancelled' AND r.work_ready_at IS NULL"
            + " OR EXISTS (SELECT 1 FROM run_cancel x WHERE x.run_id=r.run_id))),"
            + " EXISTS (SELECT 1" + RUNS_OF_F + " AND r.failure_facts LIKE '%\"pushed\":true%')";
    private static final String ROUND_ENDED = HOW_IT_ENDED + " FROM work_review_fix f WHERE f.work_item_id=? AND f.generation=?"
            + " AND f.reviewed_head=? ORDER BY f.created_at DESC,f.fix_id LIMIT 1";
    private static final String LAND_FIX_ENDED = HOW_IT_ENDED + " FROM work_land_effect f WHERE f.work_item_id=? AND f.generation=?"
            + " AND f.approved_head=? ORDER BY f.created_at DESC,f.effect_id LIMIT 1";
    private static final String UNSETTLED_ROUND = "SELECT 1 FROM work_review_fix f WHERE f.work_item_id=? AND f.generation=?"
            + " AND f.reviewed_head=? AND NOT " + WorkReviewFixHeads.SETTLED + " LIMIT 1";
    private static final String UNSETTLED_LAND_FIX = "SELECT 1 FROM work_land_effect f WHERE f.work_item_id=? AND f.generation=?"
            + " AND f.approved_head=? AND NOT (" + WorkReviewFixHeads.ITEM_SETTLED + ") LIMIT 1";
    /** An item can wait without any round or land fix, and an earlier run of it may still be at work. */
    private static final String UNSETTLED_ITEM = "SELECT 1 FROM (SELECT CAST(? AS text) AS work_item_id, now() AS created_at) f WHERE NOT ("
            + WorkReviewFixHeads.ITEM_SETTLED + ")";

    @Inject WorkClock clock;
    @Inject WorkLandFixes landFixes;
    @Inject LandSettings landSettings;

    /**
     * What an automatic try may do with the item as it stands.
     *
     * @param kinds what it may still start once a change is there; empty when only a person decides
     * @param busy something that must end first is at work: a run, a delivery, a person's {@code /fix} or a review of the
     *     head. Read without locks for {@code /fix}, so a caller that starts something asks
     *     {@link WorkReviewFixRows#manualFixHolds} too
     * @param mergedBases the base commits that a round or a land fix of this head merged already
     * @param repairMark the mark that used up the head's repair, or null
     */
    record Facts(Set<Kind> kinds, boolean busy, Set<String> mergedBases, WorkItemEvent repairMark) {
        static final Facts NONE = new Facts(Set.of(), false, Set.of(), null);

        Facts {
            kinds = Set.copyOf(kinds);
            mergedBases = Set.copyOf(mergedBases);
        }
    }

    /**
     * @param history the item's facts, oldest first; the last one is the item, under the policy that is to be asked
     * @param review the review row of the item's pull request, locked when the caller starts something
     */
    Facts of(Connection c, List<WorkItemEvent> history, WorkReviewStatusReader.Observation review) throws SQLException {
        WorkItemEvent item = history.getLast();
        if (item.progress().execution() == null || item.progress().execution().pullRequest() == null) return Facts.NONE;
        String head = item.progress().execution().head();
        Set<String> merged = new HashSet<>(WorkReviewFixHeads.mergedBases(c, item, head));
        merged.addAll(landFixes.mergedBases(c, item, head));
        return new Facts(kinds(c, history, review), busy(c, item, review), merged,
                WorkAutomaticRetry.used(history, head, Kind.REPAIR).orElse(null));
    }

    /** The limit of the item's policy that stops this kind of try, or null. */
    static String limitReached(WorkItemEvent item, Kind kind) {
        return kind == Kind.REPAIR ? item.repairLimitReached()
                : item.progress().limitReached(item.policy().limits(), "review");
    }

    private Set<Kind> kinds(Connection c, List<WorkItemEvent> history, WorkReviewStatusReader.Observation review) throws SQLException {
        WorkItemEvent item = history.getLast();
        Set<Kind> kinds = EnumSet.noneOf(Kind.class);
        if (!WorkReview.reviewAuto(item)) return kinds;
        kinds.addAll(WorkAutomaticRetry.allowed(item, ended(c, item)));
        if (WorkAutomaticRetry.landGate(item) && (!"approve".equals(item.policy().effective().get(WorkPolicy.Phase.LAND))
                || !item.progress().execution().reviewId().equals(review.review()) || review.reason() != null
                || item.gate().expiresAt() == null
                || !item.gate().expiresAt().isAfter(clock.now())
                || repaired(history, item) || WorkReviewFixHeads.made(c, item, item.progress().execution().head()))) return Set.of();
        boolean atLand = WorkItemLifecycle.landHandedOver(item);
        if (!"approve".equals(item.policy().effective().get(WorkPolicy.Phase.LAND))) {
            kinds.remove(Kind.CONTINUE);
            if (atLand) kinds.remove(Kind.REPAIR);
        }
        // The review of this head completed before: its result is no news, so it cannot pass once more.
        if (!atLand && item.progress().execution().reviewId() != null) kinds.remove(Kind.CONTINUE);
        if (atLand && !fixAttemptsLeft(c, history)) kinds.remove(Kind.REPAIR);
        String head = item.progress().execution().head();
        kinds.removeIf(kind -> WorkAutomaticRetry.used(history, head, kind).isPresent());
        return kinds;
    }

    /** A new approval on the same commit never renews a repair, even if its batch was superseded. */
    private static boolean repaired(List<WorkItemEvent> history, WorkItemEvent item) {
        String head = item.progress().execution().head();
        return history.stream().anyMatch(event -> event.generation() == item.generation()
                && ("REVIEW_FIX_REQUESTED".equals(event.milestone()) || "LAND_FIX_REQUESTED".equals(event.milestone()))
                && event.progress().execution() != null && head.equals(event.progress().execution().head()));
    }

    /** How the round or the land fix that the item's hand-off ended had ended. */
    static Ended ended(Connection c, WorkItemEvent item) throws SQLException {
        boolean atLand = WorkItemLifecycle.landHandedOver(item);
        try (PreparedStatement ps = c.prepareStatement(atLand ? LAND_FIX_ENDED : ROUND_ENDED)) {
            WorkReviewFixHeads.bind(ps, item, item.progress().execution().head());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return new Ended(null, false, false);
                String note = rs.getString(2);
                // A cancelled fix is handed over with no note; every stop by the system names its reason there.
                boolean cancelledRound = !atLand && "review_fix_stopped".equals(rs.getString(1)) && note == null;
                return new Ended(note, cancelledRound || rs.getBoolean(3), rs.getBoolean(4));
            }
        }
    }

    private boolean fixAttemptsLeft(Connection c, List<WorkItemEvent> history) throws SQLException {
        WorkItemEvent item = history.getLast();
        long used = history.stream().filter(event -> event.generation() == item.generation()
                && "LAND_FIX_REQUESTED".equals(event.milestone()) && WorkItemLifecycle.LAND_FIX_COUNTED.contains(event.reason())).count();
        return used < landSettings.get(c, item.repositoryId()).fixAttempts();
    }

    private static boolean busy(Connection c, WorkItemEvent item, WorkReviewStatusReader.Observation review) throws SQLException {
        return WorkAutomaticRetry.landGate(item) && (WorkPullRequestWatch.liveEffect(c, item)
                || WorkReviewFixRows.fixHeld(c, item.progress().execution().reviewId()))
                || "review_in_progress".equals(review.reason())
                || review.review() != null && WorkReviewFixRows.manualFixHoldsNow(c, review.review())
                || unsettledItem(c, item) || unsettled(c, item, UNSETTLED_ROUND) || unsettled(c, item, UNSETTLED_LAND_FIX);
    }

    private static boolean unsettled(Connection c, WorkItemEvent item, String query) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(query)) {
            WorkReviewFixHeads.bind(ps, item, item.progress().execution().head());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static boolean unsettledItem(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(UNSETTLED_ITEM)) {
            ps.setString(1, item.workItemId());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
