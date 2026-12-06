package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Acknowledgment;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

import java.util.concurrent.CompletionStage;

/**
 * Consumes {@code cs.agent-reviews}, the review worker's agent lane (review agents, increment 2): one separate agent's
 * paid call per record, unordered on the named pool {@code agent-reviews} ({@code SPIRE_REVIEW_AGENT_CONCURRENCY}), so
 * the agents of one review run side by side. A record is acked only once its work is done: its answer or failure was
 * announced, or a live claim of another delivery answers it (review of PR #502, H-1). Any failure before that, a read,
 * a call or an announcement, nacks it (dead-lettered for a replay), and the orchestrator's next replay or re-send asks
 * again, so no outcome depends on one delivery. A worker that dies mid-call leaves its record unacked, and Kafka
 * delivers it again. Anything that is not a {@code GenerateAgentReview} is acked and not run.
 */
@ApplicationScoped
public class AgentReviewDispatcher {

    private static final Logger LOG = Logger.getLogger(AgentReviewDispatcher.class);

    @Inject
    AgentReviewWorker worker;

    @Incoming("agent-reviews-in")
    @Acknowledgment(Acknowledgment.Strategy.MANUAL)
    @Blocking(value = "agent-reviews", ordered = false)
    public CompletionStage<Void> onCommand(Message<ActionCommand> message) {
        if (!(message.getPayload() instanceof GenerateAgentReview command)) {
            LOG.warnf("A %s arrived on cs.agent-reviews, where only agent reviews run; it was NOT run",
                    message.getPayload() == null ? "unreadable record" : message.getPayload().getClass().getSimpleName());
            return message.ack();
        }
        MDC.put("reviewId", command.reviewId());
        try {
            message.ack().toCompletableFuture().join();
            worker.generate(command);
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            // Not done: a stored answer or failure is replayed by the next delivery, and a paid call is never repeated.
            LOG.errorf(e, "GenerateAgentReview for %s did not finish; its record is not acknowledged", command.reviewId());
            return message.nack(e);
        } finally {
            MDC.remove("reviewId");
        }
    }
}
