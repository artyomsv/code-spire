package dev.codespire.contract.review;

/**
 * How a repository's review agents run on the API path (review agents, spec §2): Economy runs every selected agent in
 * one call, Standard runs each repository agent separately and the built-ins together, Thorough runs every agent
 * separately. An agent file's {@code run:} overrides the depth for that agent.
 */
public enum ReviewDepth {
    ECONOMY, STANDARD, THOROUGH;

    /** A repository that sets nothing reviews in Economy, as it did before depths existed. */
    public static final ReviewDepth DEFAULT = ECONOMY;
}
