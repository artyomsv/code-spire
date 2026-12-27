package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.ReviewIds;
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
 * "answering" mark ends, the review's harness runs are stopped and the history gets its line.
 *
 * <p>The close comes from the webhook, or from a read that found it because the webhook was lost ({@link
 * FoundPullRequestCloses}, artyomsv/code-spire#777). Both arrive on the review's ordered consumer, so no push and no
 * reopening of the same pull request is handled in between. A found close is older than the moment it is handled:
 * {@link #isLate} compares it with the last report before anything is done.
 *
 * <p>It can be repeated. Every step may run twice, and the history line is written last: with it, the close was done to
 * its end and nothing is left to do; without it, an earlier try stopped half way and all steps are done again.
 */
@ApplicationScoped
public class PullRequestClose {

    private static final Logger LOG = Logger.getLogger(PullRequestClose.class);
    private static final long NO_REVIEW = -1;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    /** Its harness review runs stop too, a reply run on a completed review included (harness reviews, step 4). */
    @Inject
    ReviewRunCancellation reviewRuns;

    /** A Re-run comes from the dashboard, not from the ordered line: this lock keeps it out of the middle of a close. */
    @Inject
    ReviewRoundLock rounds;

    @Inject
    PullRequestCloseReads reads;

    /** Whether the pull request was reported again after the forge was asked. A webhook's close is never late. */
    public boolean isLate(PullRequestClosed closed) {
        return closed.found() != null && closed.found().lastReport() != reads.find(reviewIdOf(closed))
                .map(PullRequestCloseReads.Row::lastReport).orElse(NO_REVIEW);
    }

    /** Call it on the review's ordered consumer only. */
    public void close(PullRequestClosed closed) {
        String reviewId = reviewIdOf(closed);
        if (isLate(closed)) {
            LOG.infof("review %s: its pull request was reported again after it was found %s; nothing is ended", reviewId,
                    stateOf(closed.reason()).toLowerCase(Locale.ROOT));
            return;
        }
        rounds.holding(reviewId, () -> {
            end(reviewId, closed);
            return null;
        });
    }

    private void end(String reviewId, PullRequestClosed closed) {
        String state = stateOf(closed.reason());
        Optional<PullRequestCloseReads.Row> before = reads.find(reviewId);
        boolean endedBefore = before.filter(row -> row.endedAs(state)).isPresent();
        boolean cancelled = cancel(reviewId, closed.reason());
        if (endedBefore && !cancelled) return;
        if (!cancelled && before.filter(PullRequestCloseReads.Row::showsCancelled).isEmpty()) {
            lifecycle.publishCancelAgain(reviewId, closed.reason().name());
        }
        projection.setPrState(reviewId, state);
        // Safety net: a reply still marked "answering" when the pull request ends would keep its mark for
        // good, since no review run follows a close to reset it (artyomsv/code-spire#456).
        projection.setAnswering(reviewId, false);
        // After the state: a run admitted later reads it and is refused, so only the live ones are stopped. A CancelRun
        // per run, never a second CancelReview: the run's end above is the lifecycle's.
        reviewRuns.close(reviewId);
        // The badge alone left no record of WHEN the pull request ended, or that it ended at all: the event history
        // stopped at ReviewCompleted while the header said MERGED. Last, because it says that the close is complete.
        if (!endedBefore) projection.appendEvent(reviewId, "integration", PullRequestCloseReads.CLOSE, wordsOf(closed));
    }

    /** Whether a run was cancelled now. The aggregate answers "nothing" when none was going on. */
    private boolean cancel(String reviewId, CloseReason reason) {
        return !lifecycle.handle(reviewId, new RecordCommand.CancelReview(reason.name())).isEmpty();
    }

    private static String reviewIdOf(PullRequestClosed closed) {
        return ReviewIds.reviewId(closed.repo(), closed.prId());
    }

    private static String stateOf(CloseReason reason) {
        return reason == CloseReason.MERGED ? "MERGED" : "CLOSED";
    }

    private static String wordsOf(PullRequestClosed closed) {
        CloseReason reason = closed.reason();
        String words = reason == CloseReason.MERGED ? "merged" : "closed (" + reason.name().toLowerCase(Locale.ROOT) + ")";
        return closed.found() == null ? words : words + ", " + closed.found().how();
    }
}
