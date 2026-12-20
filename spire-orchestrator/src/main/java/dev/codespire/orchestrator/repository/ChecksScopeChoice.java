package dev.codespire.orchestrator.repository;

import dev.codespire.contract.port.PullRequestLander.CheckScope;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;

/**
 * "Wait for" under "Start review: After checks finish" (V150, artyomsv/code-spire#627): the required checks, or all
 * checks. Its own column, so a repository switched to "Immediately" and back keeps its choice. Its binding lives here
 * and not in {@link RepositoryRegistry}, which is over its size (review of PR artyomsv/code-spire#630).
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
            // Never the value: a client's mistake there could be a pasted secret, and the 400 body is logged.
            throw new IllegalArgumentException("Wait for: choose REQUIRED or ALL");
        }
    }

    /** An update's value at {@code index}; null keeps the stored choice. */
    static void bindChosen(PreparedStatement statement, int index, RepositoryInput input) throws SQLException {
        statement.setString(index, input.checksScope());
    }

    /** A new repository's value at {@code index}; none sent is {@link #DEFAULT}. */
    static void bindNew(PreparedStatement statement, int index, RepositoryInput input) throws SQLException {
        statement.setString(index, input.checksScope() == null ? DEFAULT.name() : input.checksScope());
    }

    /** The stored choice of a repository row. */
    static CheckScope of(ResultSet rows) throws SQLException {
        return CheckScope.valueOf(rows.getString("checks_scope"));
    }
}
