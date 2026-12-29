package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.review.checks.SkippedStatus;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.MDC;

/**
 * Projector consuming cs.events: folds published domain events into the
 * timeline read model. The dedicated read-model service (spire-ui) takes this
 * seam over in P2.
 */
@ApplicationScoped
public class DomainEventSink {

    @Inject
    TimelineBroadcaster timeline;

    @Inject
    ReviewProjection projection;

    /** Review waits for CI: a superseded head whose successor waits for checks keeps "Waiting for checks". */
    @Inject
    ChecksWaitStore checksWaits;

    /** A skip's status, fenced to the run it ended: a revived round may already hold the header. */
    @Inject
    SkippedStatus skippedStatus;

    @Incoming("events-in")
    @Blocking
    public void on(EventEnvelope envelope) {
        if (envelope == null) {
            return; // undeserializable envelope already logged by the deserializer
        }
        // MDC (observability rule): the handler is @Blocking-synchronous, so
        // put/remove happen on the same worker thread.
        MDC.put("reviewId", envelope.streamId());
        try {
            project(envelope);
        } finally {
            MDC.remove("reviewId");
        }
    }

    private void project(EventEnvelope envelope) {
        String reviewId = envelope.streamId();
        String detail = describe(envelope.payload());
        timeline.record("domain", envelope.eventType(), reviewId, detail);
        projection.appendEvent(reviewId, "domain", envelope.eventType(), detail);
        // Terminal transitions own the read-model status; ReviewRequested's
        // initial "reviewing" is set by IntegrationSaga, so it's not re-applied here.
        switch (envelope.payload()) {
            case DomainEvent.ReviewCompleted e ->
                    projection.projectCompletion(reviewId, e, envelope.sequence());
            // Not updateStatus: a cap refusal is terminal through this same event, and 'refused' is a
            // read-model refinement of it that must not be coarsened back (see projectTerminalFailure).
            case DomainEvent.ReviewFailedTerminally failure -> {
                // Posting writes its failure synchronously. A delayed event could now name a different run.
                if ("post-comments".equals(failure.phase())) projection.postingChanged(reviewId);
                else projection.projectTerminalFailure(reviewId, failure.commit(), envelope.sequence());
            }
            // A skip for failed checks (review waits for CI) ends the run through the same event as a close.
            case DomainEvent.ReviewCancelled e -> {
                if (ChecksWaitStatus.CHECKS_FAILED.equals(e.reason())) skippedStatus.project(reviewId, envelope.sequence());
                else projection.projectCancellation(reviewId, envelope.sequence());
            }
            // The new head's run starts in the same step; when it waits for checks, that is what the review shows.
            case DomainEvent.ReviewSuperseded e -> {
                if (!checksWaits.isWaiting(reviewId)) {
                    projection.projectSuperseded(reviewId, e.commit(), envelope.sequence());
                }
            }
            default -> { /* non-terminal: event already appended above */ }
        }
    }

    private String describe(Object payload) {
        return switch (payload) {
            case DomainEvent.ReviewRequested e -> "commit " + e.commit() + " (" + e.trigger() + ")";
            case DomainEvent.ReviewPostingResumed e -> "Retrying the saved post for round " + e.round();
            case DomainEvent.ReviewSuperseded e -> "superseded " + e.commit();
            case DomainEvent.ReviewCompleted e -> "commit " + e.commit();
            case DomainEvent.ReviewCancelled e -> e.reason();
            // Anchor and severity only — the finding's message may quote source code, and the event
            // does not carry it. The finding itself was written by IntegrationSaga; this is the
            // timeline entry, so nothing is written twice.
            case DomainEvent.ConversationFindingRaised e ->
                    e.severity() + " at " + e.path() + ":" + e.line();
            // Who declined is a stable id, never a handle or an email; the reason stays in the forge thread.
            case DomainEvent.FindingDeclined e -> e.path() + ":" + e.line() + " "
                    + e.severity().name().toLowerCase(java.util.Locale.ROOT) + " declined ("
                    + e.source().name().toLowerCase(java.util.Locale.ROOT) + ") by " + e.actorId();
            default -> "";
        };
    }
}
