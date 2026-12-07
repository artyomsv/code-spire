package dev.codespire.contract.llm;

import dev.codespire.contract.review.RepoAgent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3, Decision 4: a separate agent's globs as a git pathspec, only when plain. */
class AgentPathspecTest {

    @Test
    void joinsSafeGlobs() {
        assertEquals(Optional.of(" -- ':(glob,icase)db/migration/**' ':(glob,icase)*.sql'"),
                AgentPathspec.of(List.of("db/migration/**", "*.sql")));
    }

    /**
     * Review of PR #506 (mole): the agent is selected ignoring case, so its diff must ignore case too, or a mixed-case
     * path that selected it would be left out of its diff.
     */
    @Test
    void aMixedCasePathThatSelectsTheAgentIsInItsDiff() {
        RepoAgent agent = RepoAgent.parse(".codespire.d/db.md",
                "---\nkind: agent\nname: db\npaths: [\"db/**\"]\n---\nTEST check the migrations.");

        assertTrue(agent.matchesAny(List.of("DB/migration/V1.sql")), "the agent is selected ignoring case");
        assertEquals(Optional.of(" -- ':(glob,icase)db/**'"), AgentPathspec.of(agent.paths()),
                "so its git pathspec ignores case too");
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
