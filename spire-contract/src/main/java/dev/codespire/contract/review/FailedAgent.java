package dev.codespire.contract.review;

/**
 * A review agent that did not finish (review agents, spec §6). {@code agent} is a display label: an agent's name, or
 * {@link #COMBINED} for the call that ran the combined group. {@code reason} is one line the posted summary shows.
 */
public record FailedAgent(String agent, String reason) {

    /** The label of the combined group's call. */
    public static final String COMBINED = "(combined call)";
}
