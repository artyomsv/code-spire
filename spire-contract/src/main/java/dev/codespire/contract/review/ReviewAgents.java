package dev.codespire.contract.review;

/**
 * What a review's agents may do, as the orchestrator decided it (review agents, increment 2): the review run that sent
 * the command, the repository's depth and how many repository agents run at most (Settings → General, 0 to 16; the
 * four built-ins are not counted). A command without it (an older orchestrator) reads as {@link #DEFAULT}: four agents
 * in Economy, never zero.
 */
public record ReviewAgents(int run, ReviewDepth depth, int maxRepoAgents) {

    /** The most repository agents one review may run, and the most the worker reads. */
    public static final int MAX_REPO_AGENTS_LIMIT = 16;

    /** The setting's value when nothing is stored: increment 1's fixed cap. */
    public static final int DEFAULT_MAX_REPO_AGENTS = 4;

    /** Run 1, Economy, four repository agents: a review as it ran before the setting existed. */
    public static final ReviewAgents DEFAULT = new ReviewAgents(1, ReviewDepth.ECONOMY, DEFAULT_MAX_REPO_AGENTS);

    public ReviewAgents {
        depth = depth == null ? ReviewDepth.DEFAULT : depth;
        if (run < 1) {
            throw new IllegalArgumentException("A review run counts from 1, not " + run);
        }
        if (maxRepoAgents < 0 || maxRepoAgents > MAX_REPO_AGENTS_LIMIT) {
            throw new IllegalArgumentException("At most 0 to " + MAX_REPO_AGENTS_LIMIT
                    + " repository agents run in one review, not " + maxRepoAgents);
        }
    }
}
