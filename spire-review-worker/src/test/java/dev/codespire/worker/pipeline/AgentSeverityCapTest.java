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

    @Test
    void aLowerSeverityIsKept() {
        Finding minor = blocker("docs").withSeverity(Severity.NIT);
        ReviewResult result = new ReviewResult(List.of(minor), "TEST", ModelUsage.of("TEST-model", 1, 1));
        assertSame(result, AgentSeverityCap.apply(result, AGENTS));
    }
}
