package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The repository agent severity cap, failing closed in a combined call (review agents, spec §1). */
class AgentSeverityCapTest {

    private static final Map<String, Boolean> AGENTS = Map.of("db", true, "docs", false);

    private static Finding blocker(String agent) {
        return new Finding("src/A.java", new LineRange(3, 3), Severity.BLOCKER, FindingCategory.CORRECTNESS,
                "TEST message", null, null, "TEST scenario", agent);
    }

    private static Severity capped(String agent, Map<String, Boolean> agents) {
        ReviewResult result = new ReviewResult(List.of(blocker(agent)), "TEST", ModelUsage.of("TEST-model", 1, 1));
        return AgentSeverityCap.apply(result, agents).findings().getFirst().severity();
    }

    @Test
    void builtInIsNotCapped() {
        assertEquals(Severity.BLOCKER, capped("security", AGENTS));
        assertEquals(Severity.BLOCKER, capped(" correctness ", AGENTS));
    }

    /**
     * The stated residual of Economy, kept on purpose (operator decision 2026-12-05, review of PR #500): in one combined
     * call the tag is model text, so a finding that names any built-in agent is not capped, whoever wrote it. Only a
     * target-branch writer can add an agent, and the escape can only raise a severity. Separate runs (increment 2) tag
     * in code. If this test fails, the residual was closed: update docs/UNVERIFIED.md and docs/REPO-RULES.md.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"security", "correctness", "rules", "tests"})
    void aBuiltInTagIsNotCappedEvenWhenARepositoryAgentWroteIt(String builtIn) {
        assertEquals(Severity.BLOCKER, capped(builtIn, Map.of("db", false)));
    }

    @Test
    void blockingAgentCapsAtMajor() {
        assertEquals(Severity.MAJOR, capped("db", AGENTS));
    }

    @Test
    void nonBlockingAgentCapsAtMinor() {
        assertEquals(Severity.MINOR, capped("docs", AGENTS));
    }

    @Test
    void untaggedFailsClosed() {
        assertEquals(Severity.MINOR, capped(null, AGENTS));
    }

    @Test
    void unknownTagFailsClosed() {
        assertEquals(Severity.MINOR, capped("migrations", AGENTS));
    }

    @Test
    void noAgentsChangesNothing() {
        ReviewResult result = new ReviewResult(List.of(blocker(null)), "TEST", ModelUsage.of("TEST-model", 1, 1));
        assertSame(result, AgentSeverityCap.apply(result, Map.of()));
    }

    /**
     * A model's tag is read whole (review of PR #501, security/H-1): a comma list names no one agent, so it fails
     * closed to MINOR even when it holds a built-in or a blocking agent's name. Only the merge writes such lists, after
     * each answer was capped on its own.
     */
    @Test
    void aRawCommaTagFailsClosed() {
        assertEquals(Severity.MINOR, capped("security,ok-agent", Map.of("ok-agent", false)));
        assertEquals(Severity.MINOR, capped("unknown,db", Map.of("db", true)));
        assertEquals(Severity.MINOR, capped("db,security", Map.of("db", true)));
    }

    @Test
    void aLowerSeverityIsKept() {
        Finding minor = blocker("docs").withSeverity(Severity.NIT);
        ReviewResult result = new ReviewResult(List.of(minor), "TEST", ModelUsage.of("TEST-model", 1, 1));
        assertSame(result, AgentSeverityCap.apply(result, AGENTS));
    }
}
