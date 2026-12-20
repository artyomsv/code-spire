package dev.codespire.orchestrator.repository;

import dev.codespire.contract.port.PullRequestLander.CheckScope;

import java.util.Locale;

/**
 * "Wait for" under "Start review: After checks finish" (V150, artyomsv/code-spire#627): the required checks, or all
 * checks. Its own column, so a repository switched to "Immediately" and back keeps its choice.
 */
public final class ChecksScopeChoice {

    /** What every repository from before the setting, and one that sends no choice, waits for. */
    public static final CheckScope DEFAULT = CheckScope.REQUIRED;

    private ChecksScopeChoice() {
    }

    /**
     * The stored form of an input value, or null when none was sent (create: {@link #DEFAULT}; update: keep).
     *
     * @throws IllegalArgumentException for any other value, so the resource answers 400 with the reason
     */
    public static String normalize(String value) {
        if (value == null) return null;
        try {
            return CheckScope.valueOf(value.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("Wait for: choose REQUIRED or ALL, not " + value);
        }
    }
}
