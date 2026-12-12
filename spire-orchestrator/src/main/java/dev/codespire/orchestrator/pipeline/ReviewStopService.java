package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestarts;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.review.run.ReviewRunCancellation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * Stops a review in progress at an operator's request: the dashboard's way out of a review stuck "reviewing" (live on
 * spired.dev #468, a re-run of a merged pull request that had no run left to answer it).
 *
 * <p>It ends the round the way a close does: the aggregate's {@code CancelReview} (ADR-010, so the review reads
 * "cancelled"), and a {@code CancelRun} for every live review run of the round through the supersede path a newer head
 * uses, which also refuses a dispatch of that round still in flight. A reply run is not cancelled: it answers a thread,
 * not a round. A late answer of the stopped round is dropped by the saga's guards, as a closed pull request's is. It
 * works on any pull request state, a merged one included; a re-run afterwards is refused only by its own rules.
 */
@ApplicationScoped
public class ReviewStopService {

    private static final Logger LOG = Logger.getLogger(ReviewStopService.class);

    /** The cancel reason the aggregate records. */
    static final String STOPPED = "STOPPED";

    private static final DateTimeFormatter AT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewRoundLock rounds;

    @Inject
    ReviewRunCancellation runCancellation;

    /** A failed review may have a restart scheduled, which Stop takes back. */
    @Inject
    ReviewRestarts restarts;

    Clock clock = Clock.systemUTC();

    /** Who stopped it: the stable id the event records, and the name the note shows. Never an email address. */
    public record Operator(String actorId, String displayName) {
    }

    /**
     * @throws NotFoundException when there is no such review
     * @throws ClientErrorException 409 when the review is not in progress, with the reason the dashboard shows
     */
    public void stop(RepoRef repo, long pr, Operator operator) {
        String reviewId = ReviewIds.reviewId(repo, pr);
        if (projection.commitOf(reviewId).isEmpty()) {
            throw new NotFoundException("No review for " + repo.workspace() + "/" + repo.slug() + "#" + pr);
        }
        boolean stopped = rounds.holding(reviewId, () -> stopHolding(reviewId, operator));
        if (!stopped) {
            throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                    .entity("This review is not in progress, so there is nothing to stop.").build());
        }
        LOG.infof("Review %s stopped by operator %s", reviewId, operator.actorId());
    }

    /** Under the round lock, so a forced re-run or a harness outcome never interleaves with the stop. */
    private boolean stopHolding(String reviewId, Operator operator) {
        ReviewState state = lifecycle.currentState(reviewId);
        if (!state.isReviewing()) {
            return cancelRestart(state, reviewId, operator);
        }
        lifecycle.handle(reviewId, new RecordCommand.CancelReview(STOPPED));
        runCancellation.supersede(reviewId, state.round());
        projection.clearScheduledRetry(reviewId);
        projection.setNote(reviewId, "Stopped by " + operator.displayName() + " at "
                + AT.format(Instant.now(clock).truncatedTo(ChronoUnit.MINUTES)) + ".");
        projection.appendEvent(reviewId, "operator", "ReviewStopped", "by " + operator.actorId());
        return true;
    }

    /** The failed review's scheduled restart, if any: cancelled, and the failure waits for a person. */
    private boolean cancelRestart(ReviewState state, String reviewId, Operator operator) {
        if (state.status() != ReviewState.Status.FAILED || !restarts.cancel(reviewId)) {
            return false;
        }
        projection.appendEvent(reviewId, "operator", "ReviewRestartCancelled", "by " + operator.actorId());
        projection.touch(reviewId);
        return true;
    }
}
