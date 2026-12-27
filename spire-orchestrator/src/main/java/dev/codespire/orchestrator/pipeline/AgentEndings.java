package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.readmodel.ReviewProjection;

import java.util.List;

/**
 * Ends a review whose separate agents gave nothing to post, or whose policy asks for all of them. It ends
 * {@code refused}, with the provider's note, when an agent was not sent for want of a key, and {@code failed} for every
 * other cause. The caller closes the fan-out.
 */
final class AgentEndings {

    /** The phase both endings name. */
    private static final String PHASE = "agents";

    /** What it asks and ends through. */
    record Sinks(ResultSaga saga, WorkerLlmCredentials credentials) {
    }

    private final Sinks sinks;

    AgentEndings(Sinks sinks) {
        this.sinks = sinks;
    }

    void end(FanOutKey key, List<FailedAgent> failed) {
        if (AgentFailureReasons.anyRefusedForKey(failed)) {
            sinks.saga().refusals().refuse(
                    new ReviewRefusals.Call(key.reviewId(), key.commit(), PHASE, ReviewProjection.STAGE_REVIEW),
                    ReviewRefusals.Reason.of(refusalNow(key)));
            return;
        }
        sinks.saga().onReviewFailed(new ReviewFailed(key.reviewId(), key.commit(), PHASE,
                AgentFailureReasons.text(failed), false, 1), AgentFailureReasons.outlook(failed));
    }

    /**
     * Asked again, because an agent keeps only a fixed reason and the note names the provider. A key that can pay again
     * by now does not undo the refusal: the agents were not sent, and a Re-run sends them.
     */
    private DefaultLlm refusalNow(FanOutKey key) {
        DefaultLlm now = sinks.credentials().resolveForReview(key.reviewId(),
                CallRefs.reviewSlot(key.commit(), key.run()));
        return now.isSpendable() ? DefaultLlm.noUsableKey(now.providerName()) : now;
    }
}
