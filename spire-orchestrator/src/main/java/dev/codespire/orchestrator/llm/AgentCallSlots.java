package dev.codespire.orchestrator.llm;

/**
 * The call slot of one review agent's call (review agents spec §3, "Identity: the agent goes in the slot"): the review's
 * run slot ({@link CallRefs#reviewSlot}) and {@code @<agent>}; the combined group keeps the bare slot, which is
 * Economy's. The call ref, the run id and the cost card all derive from the slot, so each agent gets its own charge and
 * {@link CallRefs} does not change.
 */
public final class AgentCallSlots {

    private AgentCallSlots() {
    }

    /** {@code abc}, {@code abc#run2}, or {@code abc#run2@security}; a null or blank agent is the combined group. */
    public static String of(String commit, int run, String agent) {
        String slot = CallRefs.reviewSlot(commit, run);
        return agent == null || agent.isBlank() ? slot : slot + "@" + agent;
    }
}
