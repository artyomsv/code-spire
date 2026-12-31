package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.Failure;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Schedules the automatic restart of a review that fails for a cause that can go away, and takes it back
 * (docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md §6). {@link FailedReviewRestart} starts it.
 *
 * <p>Called only by the saga's own failure path. A refusal ends the aggregate with the same event, so nothing may ever
 * schedule from that event: a spending cap's refusal would restart.
 */
@ApplicationScoped
public class ReviewRestarts {

    private static final Logger LOG = Logger.getLogger(ReviewRestarts.class);

    /**
     * A round one of these started belongs to the series of the failure before it. A skipped round that was revived
     * does too, or a failure and a skip that follow each other would restart for ever.
     */
    private static final Set<String> SAME_SERIES = Set.of(RestartReview.TRIGGER, ReviveReview.TRIGGER);

    @Inject
    ReviewRestartStore store;

    @Inject
    AutomaticRestartSettings settings;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    Clock clock = Clock.systemUTC();

    public record Policy(Duration atLeast, FailureOutlook outlook) {
    }

    private record Series(Failure failure, int number, Instant since) {
    }

    /**
     * Schedules a restart of the round that is failing on {@code commit}, before the aggregate records its end: a crash
     * in between leaves the review in progress, and the redelivered failure finds its row. Empty when none is scheduled.
     * Never throws: the review must end as failed whatever happens here.
     *
     * @param policy minimum wait requested by the forge and the outlook for this failure
     */
    public Optional<ReviewRestart> schedule(String reviewId, String commit, Policy policy) {
        if (policy.outlook() == FailureOutlook.STAYS) return Optional.empty();
        try {
            Optional<AutomaticRestart> values = settings.current().filter(AutomaticRestart::failed);
            ReviewState state = lifecycle.currentState(reviewId);
            if (values.isEmpty() || !state.isReviewing() || !Objects.equals(commit, state.currentCommit())) {
                return Optional.empty();
            }
            Failure failure = new Failure(reviewId, commit, state.round());
            Optional<ReviewRestart> last = store.find(reviewId);
            if (last.filter(row -> row.round() >= failure.round()).isPresent()) {
                return last.filter(row -> pending(row, failure));
            }
            Instant now = Instant.now(clock);
            Series series = last.filter(row -> continues(state, row))
                    .map(row -> new Series(failure, row.number() + 1, row.since()))
                    .orElse(new Series(failure, 1, now));
            ReviewRestart next = next(series, values.orElseThrow(), now);
            return record(notBefore(next, now.plus(policy.atLeast())), values.orElseThrow(), policy.outlook());
        } catch (RuntimeException failure) {
            LOG.warnf(failure, "review %s: its automatic restart could not be scheduled; it waits for a person", reviewId);
            return Optional.empty();
        }
    }

    /**
     * Schedules the restart of a review that already ended as failed, when its last round has none; true when it did. Only
     * for a failure that is known to have left no review on the forge ({@link RefusedPostUpgrade}).
     *
     * @param round the round that is known to have failed so; a later one says nothing about it
     */
    boolean scheduleEndedRound(String reviewId, int round) {
        Optional<AutomaticRestart> values = settings.current().filter(AutomaticRestart::failed);
        ReviewState state = lifecycle.currentState(reviewId);
        if (values.isEmpty() || state.status() != ReviewState.Status.FAILED || state.round() != round
                || "post-comments".equals(state.failurePhase())) {
            return false;
        }
        Optional<ReviewRestart> last = store.find(reviewId);
        if (last.filter(row -> row.round() >= state.round()).isPresent()) return false;
        Failure failure = new Failure(reviewId, state.currentCommit(), state.round());
        Instant now = Instant.now(clock);
        Series series = last.filter(row -> continues(state, row))
                .map(row -> new Series(failure, row.number() + 1, row.since()))
                .orElse(new Series(failure, 1, now));
        return record(next(series, values.orElseThrow(), now), values.orElseThrow(),
                FailureOutlook.CAN_GO_AWAY).isPresent();
    }

    private static ReviewRestart notBefore(ReviewRestart restart, Instant earliest) {
        return restart.dueAt().isBefore(earliest) ? new ReviewRestart(restart.failure(), restart.number(),
                restart.since(), earliest, restart.state()) : restart;
    }

    /** The restart of this failure: the next of the series the failing round belongs to, or the first of a new one. */
    private static boolean continues(ReviewState state, ReviewRestart row) {
        return Objects.equals(state.currentCommit(), row.head()) && state.runTrigger() != null
                && SAME_SERIES.contains(state.runTrigger());
    }

    private static ReviewRestart next(Series series, AutomaticRestart values, Instant now) {
        return new ReviewRestart(series.failure(), series.number(), series.since(),
                now.plus(values.interval()), State.SCHEDULED);
    }

    private static boolean pending(ReviewRestart row, Failure failure) {
        return row.failure().equals(failure) && row.state() == State.SCHEDULED;
    }

    private Optional<ReviewRestart> record(ReviewRestart restart, AutomaticRestart values, FailureOutlook outlook) {
        Optional<EndReason> over = over(restart, restart.dueAt(), values);
        if (over.isPresent()) {
            store.scheduleEnded(restart, over.orElseThrow());
            LOG.infof("review %s: round %d is not restarted (%s); it waits for a person", restart.reviewId(),
                    restart.round(), over.orElseThrow());
            return Optional.empty();
        }
        boolean written = switch (outlook) {
            case PROMPT_SAFETY_REFUSED -> store.scheduleSafety(restart);
            case CAN_GO_AWAY -> store.schedule(restart);
            case STAYS -> false;
        };
        if (!written) return store.find(restart.reviewId()).filter(row -> pending(row, restart.failure()));
        projection.appendEvent(restart.reviewId(), "result", "ReviewRestartScheduled", "restart " + restart.number()
                + " of " + values.maximum() + " is due at " + restart.dueAt());
        return Optional.of(restart);
    }

    /** Why the series has no restart {@code at} that time under these settings, or empty: the maximum, or its window. */
    static Optional<EndReason> over(ReviewRestart restart, Instant at, AutomaticRestart values) {
        if (restart.number() > values.maximum()) return Optional.of(EndReason.MAXIMUM);
        return at.isAfter(restart.since().plus(values.window())) ? Optional.of(EndReason.WINDOW)
                : Optional.empty();
    }

    /** An operator cancels the scheduled restart; false when there is none. The caller holds the review's round lock. */
    public boolean cancel(String reviewId) {
        return store.find(reviewId).filter(row -> row.state() == State.SCHEDULED)
                .filter(row -> store.end(row, EndReason.CANCELLED)).isPresent();
    }

    /** A person re-runs the review: the series is over, and a later failure starts a new one. */
    public void forget(String reviewId) {
        store.forget(reviewId);
    }
}
