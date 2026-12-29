package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RecordCommand.ContinueReview;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.ReviewRerunService;
import dev.codespire.orchestrator.pipeline.ReviewRerunService.FetchTarget;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
    /** The review step looks every few seconds. The branch of a round that has not begun is not read again before this. */
    static final Duration READ_PAUSE = Duration.ofMinutes(1);

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPreparationSweep branches;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewerRequests requests;
    @Inject ReviewProjection reviews;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject ReviewRerunService reruns;
    @Inject WorkClock clock;
    /** When an attempt may read its branch again. Only a round that has not begun has an entry. */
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
     * The lowest round whose result counts for this attempt; 0 while no round could start. The forge is only asked while
     * no lock is held, so a slow one holds nothing else of this review.
     */
    int round(WorkItemEvent item) {
        try {
            Target target = target(item);
            int round = stored(item);
            if (round == 0) round = first(item, target);
            if (round == 0 || !stillCurrent(item)) return 0;
            return asked(item, target, round) ? round : 0;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "Fresh review pending for %s", item.workItemId());
            return 0;
        }
    }

    private int first(WorkItemEvent item, Target target) {
        if (paused(item) || !startable(target, statuses.now(item))) return 0;
        ReviewState seen = lifecycle.currentState(target.review());
        if (registering(target, seen)) return 0;
        pause(item);
        if (headMoved(item)) return 0;
        int round = rounds.holding(target.review(), () -> admitted(item, target, seen));
        // Started, or the review changed meanwhile: then the next pass looks again at once.
        nextRead.remove(item.progress().attemptId());
        return round;
    }

    /**
     * A webhook has its round and has not written its header yet: the row it claimed names no commit. A floor above that round
     * would refuse its result for ever, and a forced round would take the place of its header.
     */
    private boolean registering(Target target, ReviewState seen) {
        return seen.round() > 0 && reviews.commitOf(target.review()).orElse("").isBlank();
    }

    /**
     * Asks for the reviewer. The round is stored before this, so an immediate webhook for its head cannot start a second
     * one. A round that waits for its registration has reviewed nothing yet, so a push can still come: whoever claims the
     * request reads the branch before it asks. The attempt can end during that read, so it is looked at last.
     *
     * @return false while a round that has not begun still needs its request
     */
    private boolean asked(WorkItemEvent item, Target target, int round) {
        ReviewState state = lifecycle.currentState(target.review());
        boolean begun = state.round() >= round && item.progress().execution().head().equals(state.currentCommit());
        if (!begun && paused(item)) return false;
        try {
            boolean settled = requests.ensure(item, round, () -> (begun || stillThere(item)) && stillCurrent(item));
            if (settled) nextRead.remove(item.progress().attemptId());
            return begun || settled;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "Reviewer notification pending for %s", item.workItemId());
            return begun;
        }
    }

    private boolean stillThere(WorkItemEvent item) {
        pause(item);
        return !headMoved(item);
    }

    private boolean stillCurrent(WorkItemEvent item) {
        return WorkReview.sameAttempt(item, store.load(item.workItemId()));
    }

    private void pause(WorkItemEvent item) {
        nextRead.put(item.progress().attemptId(), clock.now().plus(READ_PAUSE));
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
     * The round of this attempt, started and stored under the round lock.
     *
     * @param seen the review before the branch was read
     */
    private int admitted(WorkItemEvent item, Target target, ReviewState seen) {
        if (!stillCurrent(item)) return 0;
        int round = stored(item); // Another instance can have started it meanwhile.
        if (round > 0) return round;
        round = start(item, target, seen);
        if (round > 0) store(item, round);
        return round;
    }

    /** A push that was registered after the branch was read has started a round of its own, so the branch is read again. */
    private int start(WorkItemEvent item, Target target, ReviewState seen) {
        WorkReviewStatusReader.Observation row = statuses.now(item);
        ReviewState now = lifecycle.currentState(target.review());
        if (!startable(target, row)) return 0;
        if (now.round() != seen.round() || !Objects.equals(now.currentCommit(), seen.currentCommit())) return 0;
        // A first registration comes through the forge. Persist its floor before the request can arrive.
        return row.review() == null ? now.round() + 1
                : reruns.resumeHolding(new FetchTarget(target.repo(), target.pr(), item.progress().execution().head()), key(item), seen);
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
        transitions.underLock(item.workItemId(), new HandOver(item, store));
        nextRead.remove(item.progress().attemptId());
        return true;
    }

    /** Gives the item to the operator, unless the attempt ended while the branch was read: then nothing is written. */
    private record HandOver(WorkItemEvent seen, WorkItemStore store) implements WorkItemTransitions.Locked {
        @Override
        public WorkItemTransitions.Outcome apply(Connection c, List<EventEnvelope> history, WorkItemEvent current) throws SQLException, IOException {
            if (!WorkReview.sameAttempt(seen, current)) return null;
            WorkItemEvent handed = WorkReviewFixLifecycle.handed(current, "review_fix_head_moved", current.progress().execution());
            store.appendDecision(c, history, handed, "review-head-moved:" + seen.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, handed.reason(), handed);
        }
    }

    private Target target(WorkItemEvent item) {
        RepoRef repo = sources.get(item.sourceId())
                .orElseThrow(() -> new IllegalStateException("Work source " + item.sourceId() + " is missing")).repository();
        long pr = item.progress().execution().pullRequest().number();
        return new Target(repo, pr, ReviewIds.reviewId(repo, pr));
    }

    private static String key(WorkItemEvent item) {
        return ContinueReview.TRIGGER_PREFIX + item.progress().attemptId();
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
