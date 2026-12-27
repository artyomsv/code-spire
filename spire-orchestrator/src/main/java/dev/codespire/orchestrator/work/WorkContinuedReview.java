package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.ReviewRerunService;
import dev.codespire.orchestrator.pipeline.ReviewRerunService.FetchTarget;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** The fresh review round of the first review attempt after Continue, at the head that Continue saved. */
@ApplicationScoped
class WorkContinuedReview {
    private static final Logger LOG = Logger.getLogger(WorkContinuedReview.class);
    /** The review step looks every few seconds. A branch whose round did not start is not read again before this. */
    static final Duration READ_PAUSE = Duration.ofMinutes(1);

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPreparationSweep branches;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewerRequests requests;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject ReviewRerunService reruns;
    @Inject WorkClock clock;
    /** When an attempt may read its branch again. Only a round that has not started has an entry. */
    private final Map<UUID, Instant> nextRead = new ConcurrentHashMap<>();

    private record Target(RepoRef repo, long pr, String review) {}

    /** Whether this is that attempt, also when a review approval gate started it. */
    boolean applies(WorkItemEvent item) {
        if (item.control() == null || item.control().operator() == null) return false;
        for (WorkItemEvent event : WorkItemTransitions.facts(store.history(item.workItemId())).reversed()) {
            if (event.generation() != item.generation() || !"review".equals(event.phase())) return false;
            if ("OPERATOR_RESUMED".equals(event.milestone())) return "resume_continue".equals(event.reason());
            if ("PHASE_STARTED".equals(event.milestone()) && !Objects.equals(event.progress().attemptId(), item.progress().attemptId()))
                return false;
        }
        return false;
    }

    /**
     * The lowest round whose result counts for this attempt; 0 while no round could start. The branch is read before the
     * round lock is taken, so a slow forge holds nothing else of this review.
     */
    int round(WorkItemEvent item) {
        try {
            Target target = target(item);
            ReviewState seen = null;
            if (stored(item) == 0) {
                if (paused(item) || !startable(target, statuses.now(item))) return 0;
                seen = lifecycle.currentState(target.review());
                nextRead.put(item.progress().attemptId(), clock.now().plus(READ_PAUSE));
                if (headMoved(item)) return 0;
            }
            ReviewState before = seen;
            int round = rounds.holding(target.review(), () -> admitted(item, target, before));
            if (round > 0) nextRead.remove(item.progress().attemptId());
            return round;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "Fresh review pending for %s", item.workItemId());
            return 0;
        }
    }

    private boolean paused(WorkItemEvent item) {
        Instant next = nextRead.get(item.progress().attemptId());
        return next != null && clock.now().isBefore(next);
    }

    /** Without a row the first registration comes through the forge. A row must be this open pull request. */
    private static boolean startable(Target target, WorkReviewStatusReader.Observation row) {
        return row.review() == null || target.review().equals(row.review()) && row.open();
    }

    /**
     * Admit before notifying the forge so an immediate webhook for this head cannot start a second round.
     *
     * @param seen the review before the branch was read; null when the round had started already
     */
    private int admitted(WorkItemEvent item, Target target, ReviewState seen) {
        if (!WorkReview.sameAttempt(item, store.load(item.workItemId()))) return 0;
        int round = stored(item);
        if (round == 0) {
            round = start(item, target, seen);
            if (round == 0) return 0;
            store(item, round);
        }
        if (!WorkReview.sameAttempt(item, store.load(item.workItemId()))) return 0;
        // Retry a missing notification receipt on each pass. The round floor itself
        // prevents stale results, including while waiting for first registration.
        try {
            requests.ensure(item, round);
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "Reviewer notification pending for %s", item.workItemId());
        }
        return round;
    }

    /** A push that was registered after the branch was read has started a round of its own, so the branch is read again. */
    private int start(WorkItemEvent item, Target target, ReviewState seen) {
        WorkReviewStatusReader.Observation row = statuses.now(item);
        ReviewState now = lifecycle.currentState(target.review());
        if (seen == null || !startable(target, row)) return 0;
        if (now.round() != seen.round() || !Objects.equals(now.currentCommit(), seen.currentCommit())) {
            nextRead.remove(item.progress().attemptId());
            return 0;
        }
        // A first registration comes through the forge. Persist its floor before the request can arrive.
        return row.review() == null ? now.round() + 1
                : reruns.resumeHolding(new FetchTarget(target.repo(), target.pr(), item.progress().execution().head()), key(item));
    }

    /**
     * A review approval can come long after Continue saved the head, and a bot can push meanwhile. A round at the saved
     * head would then replace the review of the newer commit, so the item goes to the operator, as it does for a bot push
     * during the review. A branch that cannot be read throws, and it is read again after the pause.
     */
    private boolean headMoved(WorkItemEvent item) {
        String tip = branches.head(item, item.control().branch());
        if (tip == null || !tip.matches("[0-9a-f]{40}")) throw new IllegalStateException("The work branch has no readable head");
        if (tip.equals(item.progress().execution().head())) return false;
        transitions.underLock(item.workItemId(), (c, history, current) -> {
            if (!WorkReview.sameAttempt(item, current)) return null;
            WorkItemEvent handed = WorkReviewFixLifecycle.handed(current, "review_fix_head_moved", current.progress().execution());
            store.appendDecision(c, history, handed, "review-head-moved:" + item.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, handed.reason(), handed);
        });
        nextRead.remove(item.progress().attemptId());
        return true;
    }

    private Target target(WorkItemEvent item) {
        RepoRef repo = sources.get(item.sourceId())
                .orElseThrow(() -> new IllegalStateException("Work source " + item.sourceId() + " is missing")).repository();
        long pr = item.progress().execution().pullRequest().number();
        return new Target(repo, pr, ReviewIds.reviewId(repo, pr));
    }

    private static String key(WorkItemEvent item) {
        return "resume-review:" + item.progress().attemptId();
    }

    /** The round this attempt started, or 0. */
    private int stored(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT outcome FROM work_activity_receipt WHERE work_item_id=? AND channel=? AND delivery_id=?")) {
            ps.setString(1, item.workItemId());
            ps.setString(2, WorkReviewerRequests.CHANNEL);
            ps.setString(3, key(item));
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Integer.parseInt(rs.getString(1)) : 0; }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private void store(WorkItemEvent item, int round) {
        try (Connection c = dataSource.getConnection()) {
            WorkItemControl.receipt(c, item.workItemId(), WorkReviewerRequests.CHANNEL, key(item), Integer.toString(round));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
}
