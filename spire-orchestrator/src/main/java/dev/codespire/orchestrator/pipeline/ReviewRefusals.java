package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import org.jboss.logging.Logger;

/**
 * Ends a review because policy refused to spend on it. Mirrors {@link ResultSaga#onReviewFailed}'s terminal shape so the
 * aggregate leaves REVIEWING — without that the review sits there until REVIEW_STUCK fires, blaming a webhook or a
 * worker for what was a deliberate decision, and ADR-024's archive guard refuses to clear anything still 'reviewing'.
 *
 * <p>Status is 'refused', not 'failed': the archive guard, the attention queries and the reviews list all key on
 * status, so filing a policy decision as an infrastructure failure would put it in the same bucket as a genuine outage.
 * This project split pr_state out of status for the same reason — two different facts cannot share one badge.
 *
 * <p>{@code setError} is deliberately NOT called. There is no provider or worker error here, and populating it would
 * make the detail page show an infrastructure error for a policy decision.
 */
final class ReviewRefusals {

    private static final Logger LOG = Logger.getLogger(ReviewRefusals.class);

    /** What it writes to. */
    record Sinks(ReviewProjection projection, PostPendingStore postPending, TimelineBroadcaster timeline,
                 ReviewLifecycleService lifecycle) {
    }

    /** The call that will not be made, and the pipeline stage the review stops on. */
    record Call(String reviewId, String commit, String phase, int stage) {
    }

    /** Why: for the timeline, for the review page, and for the log, the one surface no viewer reads. */
    record Reason(String detail, String note, String logDetail) {

        /** A paid call is keyed by its review's run, so none is made for a run that is only guessed. */
        static final Reason ROUND_UNKNOWN = new Reason("the review's run number could not be read",
                "The database did not answer, so this review was not started. Press Re-run to try again.",
                "the review's run number could not be read");

        static Reason of(CapRefusal refusal) {
            // logDetail, not detail: the log is where the configured limit belongs beside the measured figure.
            return new Reason(refusal.detail(), refusal.note(), refusal.logDetail());
        }

        static Reason of(DefaultLlm llm) {
            return new Reason(llm.detail(), llm.note(), llm.detail());
        }
    }

    private final Sinks sinks;

    ReviewRefusals(Sinks sinks) {
        this.sinks = sinks;
    }

    /**
     * A paid command that will not be issued for want of a credential, said out loud: timeline note, dashboard note and
     * a WARN. The dashboard note is what turns "nothing happened" into "here is what to fix". A provider with no key
     * that can pay ends the review {@code refused}; the older causes leave it {@code reviewing}.
     */
    void stopUnspendable(Call call, DefaultLlm llm) {
        if (llm.isKeyRefusal()) {
            refuse(call, Reason.of(llm));
            return;
        }
        sinks.timeline().record("result", "skipped:" + call.phase(), call.reviewId(), llm.detail());
        sinks.projection().setNote(call.reviewId(), llm.note());
        LOG.warnf("Skipping %s for %s — %s", call.phase(), call.reviewId(), llm.detail());
    }

    void refuse(Call call, Reason reason) {
        String reviewId = call.reviewId();
        sinks.projection().clearScheduledRetry(reviewId);
        PostPendingStore.release(sinks.postPending(), reviewId); // an earlier run's held post: the review ends here
        sinks.timeline().record("result", "refused:" + call.phase(), reviewId, reason.detail());
        sinks.projection().updateStatus(reviewId, "refused", call.stage());
        sinks.projection().setNote(reviewId, reason.note());
        LOG.warnf("Refused %s for %s — %s", call.phase(), reviewId, reason.logDetail());
        // retryable=false, so the decider yields a terminal state and the run leaves REVIEWING.
        sinks.lifecycle().handle(reviewId, new RecordCommand.RecordFailure(call.commit(), call.phase(), false));
    }
}
