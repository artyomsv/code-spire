package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;

/**
 * Publishes one separate review agent's call to {@code cs.agent-reviews}, keyed by reviewId (review agents, increment
 * 2). Its own lane, read unordered by the review worker: on the ordered {@code cs.commands} the agents of one review
 * would run one after another and hold the review's partition for all of them.
 */
@ApplicationScoped
public class AgentReviewEmitter {

    @Inject
    TimelineBroadcaster timeline;

    @Inject
    @Channel("agent-reviews-out")
    Emitter<GenerateAgentReview> agents;

    /** Awaits the broker ack: a failed publish throws, and the caller leaves the entry undispatched. */
    public void emit(GenerateAgentReview command) {
        KafkaSends.sendAndAwait(agents, command.reviewId(), command,
                "GenerateAgentReview " + command.agent() + " for " + command.reviewId());
        timeline.record("command", "GenerateAgentReview", command.reviewId(),
                command.agent() == null ? "the combined call" : command.agent());
    }
}
