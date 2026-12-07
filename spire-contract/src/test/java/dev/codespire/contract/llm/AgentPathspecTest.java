package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Review agents, increment 3, Decision 4: a separate agent's globs as a git pathspec, only when plain. */
class AgentPathspecTest {

    @Test
    void joinsSafeGlobs() {
        assertEquals(Optional.of(" -- ':(glob)db/migration/**' ':(glob)*.sql'"),
                AgentPathspec.of(List.of("db/migration/**", "*.sql")));
    }

    @Test
    void anUnsafeGlobFallsBackToTheWholeDiff() {
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("db/**", "a b/**")));
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("x'/**")));
        assertEquals(Optional.empty(), AgentPathspec.of(List.of("$(id)/**")));
    }

    @Test
    void noGlobsIsNoPathspec() {
        assertEquals(Optional.of(""), AgentPathspec.of(List.of()));
    }
}
