package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The agent lane acknowledges a record only once its work is done and announced (review of PR #502, H-1 round 4): a
 * read or an announcement that fails leaves the record unacknowledged (nacked, so it is dead-lettered for a replay)
 * and a later delivery publishes; a delivery a live claim answers is acknowledged, because the claim's owner holds
 * its own record until it publishes.
 */
class AgentReviewDispatcherTest extends AgentReviewWorkerFixture {

    private final List<String> outcomes = new ArrayList<>();
    private AgentReviewDispatcher dispatcher;

    @BeforeEach
    void dispatcher() {
        dispatcher = new AgentReviewDispatcher();
        dispatcher.worker = worker;
    }

    /** The recovery delivery itself fails to read the stored answer once: not acknowledged, and the next publishes. */
    @Test
    void aReplayWhoseReadFailsIsNotAcknowledged() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        emitFailure = new IllegalStateException("TEST broker gone"); // stored, then its announcement lost
        dispatcher.onCommand(delivery(command));
        ReviewResult stored = storedAnswer("security", 1);
        idempotency.readFailure = new IllegalStateException("TEST store unreachable");

        dispatcher.onCommand(delivery(command.toReplay()));
        dispatcher.onCommand(delivery(command.toReplay()));

        assertEquals(List.of("nack", "nack", "ack"), outcomes, "acknowledged only once it was announced");
        assertEquals(1, prompts.size(), "one paid call");
        AgentReviewGenerated replayed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(1, emitted.size());
        assertEquals(stored.findings().size(), replayed.findings());
        assertNotNull(replayed.usage(), "charged once, under the agent's own ref");
        assertNull(replayed.failure());
        assertEquals(stored.findings(), storedAnswer("security", 1).findings(), "the merge reads the same findings");
    }

    /** A paid command whose announcement fails after the answer was stored: its redelivery replays it, no second call. */
    @Test
    void aPaidCommandWhoseAnnouncementFailsIsNotAcknowledged() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        emitFailure = new IllegalStateException("TEST broker gone");

        dispatcher.onCommand(delivery(command));
        dispatcher.onCommand(delivery(command));

        assertEquals(List.of("nack", "ack"), outcomes);
        assertEquals(1, prompts.size(), "the redelivery replayed the stored answer");
        assertEquals(1, assertInstanceOf(AgentReviewGenerated.class, emitted.getLast()).findings());
    }

    /** A copy that finds the call's live claim is acknowledged: the owner's own record waits for its answer. */
    @Test
    void aCopyAnsweredByALiveClaimIsAcknowledgedAfterTheOwner() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        duringCall = () -> dispatcher.onCommand(delivery(command));

        dispatcher.onCommand(delivery(command));

        assertEquals(List.of("ack", "ack"), outcomes, "the copy at once, the owner after its answer");
        assertEquals(1, emitted.size());
        assertEquals(1, prompts.size());
    }

    private Message<ActionCommand> delivery(GenerateAgentReview command) {
        return Message.<ActionCommand>of(command, () -> {
            outcomes.add("ack");
            return CompletableFuture.completedFuture(null);
        }, failure -> {
            outcomes.add("nack");
            return CompletableFuture.completedFuture(null);
        });
    }
}
