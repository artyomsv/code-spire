package dev.codespire.orchestrator.repository;

import java.util.Locale;

/**
 * A repository's "When an agent fails" (V130, review agents spec §6): what a review does when one of its separate agents
 * does not finish. It is read when the review's agents fan out and pinned on that review, so a change mid-review does
 * not change it.
 */
public enum AgentFailurePolicy {
    /** Post the agents that finished, name the ones that did not, and never approve. */
    POST_WHAT_FINISHED,
    /** Post nothing: the review fails, naming the agents that did not finish. */
    FAIL_REVIEW;

    /** What every repository from before the setting, and an unknown one, does. */
    public static final AgentFailurePolicy DEFAULT = POST_WHAT_FINISHED;

    /**
     * The stored form of an input value, or null when none was sent (create: {@link #DEFAULT}; update: keep).
     *
     * @throws IllegalArgumentException for any other value, so the resource answers 400 with the reason
     */
    public static String normalize(String value) {
        if (value == null) return null;
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("When an agent fails: choose POST_WHAT_FINISHED or FAIL_REVIEW, not " + value);
        }
    }
}
