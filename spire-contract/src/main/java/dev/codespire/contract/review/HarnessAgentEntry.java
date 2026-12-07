package dev.codespire.contract.review;

import java.util.List;

/**
 * One entry of a harness review's separate runs (review agents, increment 3): the run of one agent, or the lead run (the
 * combined group, the reconcile, or both). It rides the four harness review messages; null on a message is today's
 * single run.
 *
 * @param agent   the separate agent's name; null for the lead entry
 * @param attempt the prepare attempt, from 1; 0 when the sender cannot know it (a finish)
 * @param paths   a separate repository agent's {@code paths} globs, filled by the prepare only; empty for any other
 */
public record HarnessAgentEntry(String agent, int attempt, List<String> paths) {

    public HarnessAgentEntry {
        if (attempt < 0) {
            throw new IllegalArgumentException("A harness agent entry's attempt counts from 1 (0: unknown), not "
                    + attempt);
        }
        paths = paths == null ? List.of() : List.copyOf(paths);
    }

    /** The lead entry at {@code attempt}. */
    public static HarnessAgentEntry lead(int attempt) {
        return new HarnessAgentEntry(null, attempt, List.of());
    }

    /** {@code agent}'s entry at {@code attempt}; a null agent is the lead. */
    public static HarnessAgentEntry of(String agent, int attempt) {
        return new HarnessAgentEntry(agent, attempt, List.of());
    }

    /**
     * True for the lead entry: the combined group, the reconcile, or both. Not named {@code isLead}: Jackson would
     * write it on the wire as a property.
     */
    public boolean leadEntry() {
        return agent == null;
    }

    /** The same entry with the agent's globs; every other component carried through (the wither rule). */
    public HarnessAgentEntry withPaths(List<String> globs) {
        return new HarnessAgentEntry(agent, attempt, globs);
    }

    /** What a summary or a failure names: the agent, or the combined call's label for the lead. */
    public String label() {
        return agent == null ? FailedAgent.COMBINED : agent;
    }
}
