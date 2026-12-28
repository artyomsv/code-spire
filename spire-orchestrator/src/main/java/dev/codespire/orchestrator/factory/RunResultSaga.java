package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.smallrye.common.annotation.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

/**
 * Projects each run result onto the {@code factory_run} read model. Blocking, like every other
 * consumer here: the projection is a JDBC write, and a JDBC write on the event loop is the class
 * of stall this codebase has already paid for once.
 */
@ApplicationScoped
public class RunResultSaga {

    private static final Logger LOG = Logger.getLogger(RunResultSaga.class);

    private static final String MDC_RUN_ID = "runId";

    @Inject
    dev.codespire.orchestrator.work.WorkDelivery delivery;

    @Inject
    FactoryRunProjection projection;

    @Inject
    RunCancels cancels;

    @Inject
    RunCharges charges;

    @Inject
    RunCredentialFeedback credentials;

    @Inject
    FactoryPullRequests pullRequests;

    @Inject
    dev.codespire.orchestrator.work.WorkItemRunBridge workItems;

    @Inject
    dev.codespire.orchestrator.work.WorkDeliveryStores deliveryStores;

    @Inject
    dev.codespire.orchestrator.work.WorkMisplaced misplaced;

    @Inject
    dev.codespire.orchestrator.work.WorkDraftResults drafts;

    @Inject
    dev.codespire.orchestrator.review.run.ReviewRunBindings reviewRuns;

    @Inject
    dev.codespire.orchestrator.review.run.ReviewRunCharges reviewCharges;

    @Inject
    dev.codespire.orchestrator.review.run.ReviewRunResults reviewResults;

    @Incoming("run-results-in")
    @Blocking
    public void on(RunResult result) {
        if (result == null) {
            // A poison record. Dropped, not dead-lettered: returning normally ACKS the record,
            // and cs.dlq is reached by a nack. The deserializer already logged it at ERROR, which
            // is the only trace there will be — said plainly because "it is on cs.dlq" sent a
            // reader to a screen that would be empty.
            return;
        }
        // An observation is no run outcome: it is stored against the seat, and nothing below applies to it.
        if (result instanceof RunCredentialObserved observed) {
            credentials.observed(observed);
            return;
        }
        if (result instanceof dev.codespire.contract.event.RunPublicationClaimed claimed) {
            delivery.claimed(claimed);
            return;
        }
        // Readiness already projected and charged this build. Only the delivery attempt ended.
        if (result instanceof dev.codespire.contract.event.RunPublicationParked parked) {
            delivery.parked(parked);
            return;
        }
        // No outcome either: the run is as it was, and only its delivery waits.
        if (result instanceof RunWorkStoreUnavailable unanswered) {
            deliveryStores.onUnavailable(unanswered);
            return;
        }
        // Nor is this one: a worker got work for a build of another host, and started nothing.
        if (result instanceof RunWorkHeldElsewhere givenBack) {
            misplaced.onHeldElsewhere(givenBack);
            return;
        }
        MDC.put(MDC_RUN_ID, result.runId());
        try {
            LOG.infof("run result %s", result.getClass().getSimpleName());
            // A draft artifact bound to another attempt is refused here too, before it can be projected or charged (M4 slice 3),
            // and so is a review answer naming a call its row does not store (harness reviews, step 4).
            if(!workItems.acceptsBinding(result) || !drafts.acceptsBinding(result) || !reviewRuns.acceptsBinding(result))return;
            projection.apply(result);
            // A cancel that was sent before this worker was there reached nobody (artyomsv/code-spire#678). It is only made
            // due here: the results of the other runs must not wait for the control topic.
            if (result instanceof RunResult.RunStarted) cancels.started(result.runId());
            // AFTER the projection, deliberately. The run's outcome is the fact an operator is
            // waiting on; the ledger write is best-effort and says so if it fails, so ordering it
            // first would let a ledger outage delay a terminal status that is already known.
            charges.record(result);
            credentials.reactTo(result);
            // A review run's result is the review's (harness reviews, step 4): charged once under its call slot, handed to
            // the review-run port, and no further. It has no draft or work-run row and pushed nothing to propose.
            if (projection.kindOf(result.runId()).filter(RunKind::isReview).isPresent()) {
                toReview(result);
                return;
            }
            // A specification or plan run pushed nothing to propose, and the work-run inbox holds no row for it: its own
            // inbox claims every result it has, a failure included, so none falls through to the proposal below.
            if (drafts.accept(result)) return;
            if (result instanceof RunWorkArtifact) return;
            if(workItems.accept(result))return;
            // LAST, and after the projection on purpose: it reads the row the projection just
            // wrote, it talks to a forge, and it must not delay the terminal status an operator is
            // waiting on. It records its own failures and throws none of them back here.
            pullRequests.propose(result);
        } finally {
            MDC.remove(MDC_RUN_ID);
        }
    }

    /** The call a review result answers: its own binding, or for a result that carries none (a failure), its row's. */
    private void toReview(RunResult result) {
        java.util.Optional<dev.codespire.contract.review.ReviewRunBinding> binding =
                result instanceof dev.codespire.contract.event.RunReviewArtifact answer
                        ? java.util.Optional.of(answer.review()) : projection.reviewBindingOf(result.runId());
        binding.ifPresentOrElse(call -> {
            reviewCharges.record(result, call);
            reviewResults.accept(result, call);
        }, () -> LOG.errorf("review run %s has no review call on its row, so its result is neither charged nor recorded",
                result.runId()));
    }
}
