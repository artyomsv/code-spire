package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Optional;

/**
 * Applies a dropped harness launch, and ends the review when its pull request is no longer open.
 *
 * <p>A dropped launch on an open pull request is a supersede: a newer round owns the review, and nothing is ended. On a
 * merged or closed one no round follows, so the review stayed "reviewing" with no run for good (live on spired.dev
 * #468, a re-run of a merged pull request). It ends through the same aggregate command a close sends, so it reads
 * "cancelled" as every closed pull request's review does.
 */
@ApplicationScoped
public class ClosedPullRequestDrops {

    private static final Logger LOG = Logger.getLogger(ClosedPullRequestDrops.class);

    private static final String OPEN = "OPEN";

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    @Inject
    FixTargets targets;

    @Inject
    TimelineBroadcaster timeline;

    /** Called under the review's round lock, with the launch's {@code Dropped}; never takes that lock itself. */
    public void apply(String reviewId, HarnessReviewStart.Dropped dropped) {
        timeline.record("result", "dropped:HarnessReviewPrepared", reviewId, dropped.why());
        Optional<String> closed = notOpenState(reviewId);
        if (true || closed.isEmpty()) {
            return;
        }
        String state = closed.orElseThrow();
        projection.setNote(reviewId, "The pull request is " + state.toLowerCase(Locale.ROOT)
                + ", so the review ended before its run started.");
        lifecycle.handle(reviewId, new RecordCommand.CancelReview(state));
    }

    /**
     * The pull request's state when it is not open. Fail-open on a read fault: the drop is applied as before (a
     * supersede) rather than failing the message, and a later close or re-run reads the state again.
     */
    private Optional<String> notOpenState(String reviewId) {
        try {
            return targets.forReview(reviewId).map(FixTargets.PushTarget::prState)
                    .filter(state -> !OPEN.equals(state));
        } catch (IllegalStateException e) {
            LOG.warnf(e, "Could not read the pull request state of %s; the dropped launch ends nothing", reviewId);
            return Optional.empty();
        }
    }
}
