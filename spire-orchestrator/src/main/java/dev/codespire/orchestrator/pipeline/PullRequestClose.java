package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Optional;

/**
 * What the end of a pull request does to its review: the run is cancelled, the pull request's state is set, the
 * "answering" mark ends, the history gets its line and the review's harness runs are stopped.
 *
 * <p>Two ways in. {@link #reported} is the close webhook's. {@link #found} is for a close that no webhook reported
 * (artyomsv/code-spire#777): the hourly check ({@link ClosedPullRequestCheck}) and the wait for checks read it from the
 * forge. A read is older than the moment it is acted on, so {@code found} takes what the caller {@link #seen saw}
 * before it asked, and does nothing when the review has a newer round, or when the forge has reported anything of the
 * pull request since: that report may be its reopening.
 */
@ApplicationScoped
public class PullRequestClose {

    private static final Logger LOG = Logger.getLogger(PullRequestClose.class);

    private static final String OPEN = "OPEN";

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    /** Its harness review runs stop too, a reply run on a completed review included (harness reviews, step 4). */
    @Inject
    ReviewRunCancellation reviewRuns;

    @Inject
    ReviewRoundLock rounds;

    @Inject
    PullRequestCloseReads reads;

    /** The review before the forge was asked: its round, and the last report of its pull request (0 for none). */
    public record Seen(String reviewId, int round, long lastReport) {
    }

    /** How a pull request ended, or empty while it is open or its phase is not known. */
    public static Optional<CloseReason> reasonOf(PullRequestPhase phase) {
        return switch (phase) {
            case MERGED -> Optional.of(CloseReason.MERGED);
            case CLOSED -> Optional.of(CloseReason.DECLINED);
            case OPEN, UNKNOWN -> Optional.empty();
        };
    }

    /** The close webhook: cancels whatever run the review has, through the aggregate. */
    public void reported(String reviewId, CloseReason reason) {
        lifecycle.handle(reviewId, new RecordCommand.CancelReview(reason.name()));
        projection.setPrState(reviewId, stateOf(reason));
        finish(reviewId, wordsOf(reason));
    }

    /** What {@link #found} compares with. Call it BEFORE the forge is asked. */
    public Seen seen(String reviewId) {
        return seen(reviewId, lifecycle.currentState(reviewId).round());
    }

    /** {@link #seen(String)} for a caller that knows the round it acts for. */
    public Seen seen(String reviewId, int round) {
        return new Seen(reviewId, round, reads.find(reviewId).map(PullRequestCloseReads.Row::lastReport).orElse(0L));
    }

    /**
     * The forge says that the pull request ended, and no webhook said so. True when the review is ended now, by this
     * call or by an earlier one; false when it moved on since {@code seen}, and then nothing is ended: the caller asks
     * again later. Takes the review's round lock, so the caller must not hold it.
     *
     * @param how how it was found, for the review's history
     */
    public boolean found(Seen seen, CloseReason reason, String how) {
        return rounds.holding(seen.reviewId(), () -> endHolding(seen, reason, how));
    }

    /**
     * Under the round lock, which a Re-run, a restart and a run that waits for its checks take too. A push whose review
     * starts at once does not take it, so the round is fenced again by the aggregate and the pull request's state is
     * checked once more after the write.
     */
    private boolean endHolding(Seen seen, CloseReason reason, String how) {
        String reviewId = seen.reviewId();
        Optional<PullRequestCloseReads.Row> row = reads.find(reviewId);
        if (row.isEmpty() || row.orElseThrow().archived() || row.orElseThrow().lastReport() != seen.lastReport()) {
            return false;
        }
        if (!runEnded(seen, reason)) return false;
        if (!OPEN.equals(row.orElseThrow().prState())) {
            reviewRuns.close(reviewId);
            return true;
        }
        projection.setPrState(reviewId, stateOf(reason));
        if (reportedSince(seen)) {
            projection.setPrState(reviewId, OPEN);
            LOG.infof("review %s: the forge reported its pull request again during the close; it stays open", reviewId);
            return false;
        }
        finish(reviewId, wordsOf(reason) + ", " + how);
        LOG.infof("review %s: its pull request is %s, %s", reviewId, stateOf(reason).toLowerCase(Locale.ROOT), how);
        return true;
    }

    /**
     * Ends the run of the very round that was seen. {@code SkipReview} and not {@code CancelReview}: the aggregate takes
     * it only for this commit and this round, so a push accepted a moment ago keeps its run.
     */
    private boolean runEnded(Seen seen, CloseReason reason) {
        ReviewState state = lifecycle.currentState(seen.reviewId());
        if (state.round() != seen.round()) return false;
        if (!state.isReviewing()) return true;
        return !lifecycle.handle(seen.reviewId(),
                new RecordCommand.SkipReview(state.currentCommit(), state.round(), reason.name())).isEmpty();
    }

    /**
     * Whether a report of the pull request came in while its state was written. The saga records a report before it
     * writes OPEN, so an OPEN this close wrote over is always seen here, and one that comes later stands by itself.
     */
    private boolean reportedSince(Seen seen) {
        return reads.find(seen.reviewId()).filter(now -> now.lastReport() == seen.lastReport()).isEmpty();
    }

    /** After the state is written: a run admitted later reads it and is refused, so only the live ones are stopped. */
    private void finish(String reviewId, String detail) {
        // Safety net: a reply still marked "answering" when the pull request ends would keep its mark for
        // good, since no review run follows a close to reset it (artyomsv/code-spire#456).
        projection.setAnswering(reviewId, false);
        // The badge alone left no record of WHEN the pull request ended, or that it ended at all: the event history
        // stopped at ReviewCompleted while the header said MERGED.
        projection.appendEvent(reviewId, "integration", "PullRequestClosed", detail);
        // A CancelRun per run, never a second CancelReview: the run's end above is the lifecycle's.
        reviewRuns.close(reviewId);
    }

    private static String stateOf(CloseReason reason) {
        return reason == CloseReason.MERGED ? "MERGED" : "CLOSED";
    }

    private static String wordsOf(CloseReason reason) {
        return reason == CloseReason.MERGED ? "merged" : "closed (" + reason.name().toLowerCase(Locale.ROOT) + ")";
    }
}
