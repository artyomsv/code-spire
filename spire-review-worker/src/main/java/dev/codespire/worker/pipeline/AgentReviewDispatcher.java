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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Consumes {@code cs.agent-reviews}, the review worker's agent lane (review agents, increment 2): one separate agent's
 * paid call per record, unordered on the named pool {@code agent-reviews} ({@code SPIRE_REVIEW_AGENT_CONCURRENCY}), so
 * the agents of one review run side by side. A record is acked once its claim row is written, as the run worker's
 * review lane is: a worker that dies mid-call loses that command, and the orchestrator's deadline fails the agent.
 * Anything that is not a {@code GenerateAgentReview} is acked and not run.
 */
@ApplicationScoped
public class AgentReviewDispatcher {

    private static final Logger LOG = Logger.getLogger(AgentReviewDispatcher.class);

    private static final CompletionStage<Void> DONE = CompletableFuture.completedFuture(null);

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
        AtomicBoolean acked = new AtomicBoolean();
        try {
            worker.generate(command, () -> {
                message.ack().toCompletableFuture().join();
                acked.set(true);
            });
            return DONE;
        } catch (RuntimeException e) {
            if (!acked.get()) {
                // Before the claim: nothing was paid, and the failure strategy dead-letters the record for a replay.
                return message.nack(e);
            }
            LOG.errorf(e, "GenerateAgentReview for %s failed after its record was acked", command.reviewId());
            return DONE;
        } finally {
            MDC.remove("reviewId");
        }
    }
}
