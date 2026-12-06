package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Held;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Silence;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

/**
 * Recovers an agent's answer that was paid for and stored but never announced (review of PR #502, H-1): a worker that
 * stored its answer and died before emitting it. Once no call can store an answer any more (a lease past the deadline),
 * each silent entry is sent a replay-only command, and another each lease it stays silent up to the ceiling (a send is
 * not a delivery: a lost one is followed by the next). It carries no credential and starts no call, so it is sent without
 * the spend gate and the provider and account checks a paid dispatch passes: a cap reached since, or a provider switched
 * off, never loses an answer already paid for. The replayed answer is charged under the agent's own call ref (charged
 * once) and applied once, as any answer is. The sweep runs this before it fails anything for silence.
 */
@ApplicationScoped
public class AgentRecovery {

    private static final Logger LOG = Logger.getLogger(AgentRecovery.class);

    @Inject AgentCallStore calls;
    @Inject AgentReviewEmitter agentCommands;

    /** Sends every silent entry of {@code held}'s fan-out its replay-only command; the caller holds the round lock. */
    void replayStored(Held held, Silence silence) {
        for (Entry entry : calls.unreplayed(held.key(), silence)) {
            try {
                agentCommands.emit(replay(held, entry));
                calls.markReplayed(held.key(), entry.agent(), silence.now());
            } catch (RuntimeException e) {
                // Not marked: the next sweep sends it again, and the ceiling ends the wait if it never can.
                LOG.warnf(e, "Could not send the replay of %s for %s", entry.agent(), held.key().reviewId());
            }
        }
    }

    /** What the worker needs to find the stored answer: the review, commit, run, agent and attempt; nothing to pay with. */
    static GenerateAgentReview replay(Held held, Entry entry) {
        AgentFanOut.FanOutKey key = held.key();
        return new GenerateAgentReview(key.reviewId(), ReviewIds.parse(key.reviewId()).repo(), held.prId(), key.commit(),
                key.run(), AgentFanOut.wire(entry.agent()), entry.attempt(), held.contextRef(), held.agents(), null,
                held.verdicts(), null, null, held.deadline(), null, null, true);
    }
}
