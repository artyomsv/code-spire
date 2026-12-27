package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.llm.AgentCallSlots;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ReviewKeyUse;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;

import java.util.Optional;
import java.util.UUID;

/**
 * Which API key a separate agent's call was sent with. Its charge and the check after its failure both ask here: the
 * round can go on with another key while the call is out, and that key neither paid nor failed.
 */
final class AgentCallKeys {

    private AgentCallKeys() {
    }

    /**
     * The key of the call's last send; the round's for a call sent before each call's key was recorded.
     *
     * @param agent null, blank or {@link dev.codespire.contract.review.FailedAgent#COMBINED} for the combined group
     */
    static Optional<UUID> of(ReviewKeyUse keyUse, FanOutKey round, String agent) {
        return keyUse.keyOf(round.reviewId(), AgentCallSlots.sentWith(round.commit(), round.run(), agent))
                .or(() -> keyUse.keyOf(round.reviewId(), CallRefs.reviewSlot(round.commit(), round.run())));
    }
}
