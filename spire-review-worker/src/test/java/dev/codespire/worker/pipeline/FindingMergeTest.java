package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.worker.pipeline.FindingMerge.AgentAnswer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Merging separate agents' answers into one review (review agents spec §5, as refined 2026-12-06). */
class FindingMergeTest {

    private static Finding finding(String agent, Severity severity, FindingCategory category, int start, int end) {
        return new Finding("src/TEST.java", new LineRange(start, end), severity, category,
                "TEST " + agent + " message", null, null, "TEST scenario", agent);
    }

    private static AgentAnswer answer(String agent, Finding... findings) {
        return new AgentAnswer(agent, new ReviewResult(List.of(findings), "TEST summary " + agent,
                ModelUsage.of("TEST-model", 10, 5)));
    }

    private static List<Finding> merged(AgentAnswer... answers) {
        return FindingMerge.merge(List.of(answers), List.of()).findings();
    }

    /**
     * Round-aware re-review: an agent that read the change since the last head names it; one that read its whole
     * slice does not. The merged review read the delta when any agent did, so the round line can say so.
     */
    @Test
    void theMergeNamesTheHeadAnAgentReadTheDeltaFrom() {
        AgentAnswer whole = answer("db");
        AgentAnswer delta = new AgentAnswer("correctness", answer("correctness").result()
                .withDeltaFrom("be8c7b471609f9320fb0e738aa108721a04e9298"));

        assertEquals("be8c7b471609f9320fb0e738aa108721a04e9298",
                FindingMerge.merge(List.of(whole, delta), List.of()).deltaFrom());
        assertNull(FindingMerge.merge(List.of(whole), List.of()).deltaFrom());
    }

    @Test
    void overlappingSameCategoryIsOne() {
        List<Finding> findings = merged(
                answer("correctness", finding("correctness", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 12)),
                answer("migrations", finding("migrations", Severity.MINOR, FindingCategory.CORRECTNESS, 12, 14)));

        assertEquals(1, findings.size(), findings.toString());
        assertEquals("correctness,migrations", findings.getFirst().agent());
    }

    /**
     * A finding that matches two others that do not match each other joins all three (review of PR #501,
     * code-quality/M-1), whatever order the answers come in.
     */
    @Test
    void aBridgingFindingJoinsAllThreeInEveryOrder() {
        AgentAnswer security = answer("security",
                finding("security", Severity.MINOR, FindingCategory.CORRECTNESS, 10, 10)
                        .withScenario("TEST short"));
        AgentAnswer correctness = answer("correctness",
                finding("correctness", Severity.MINOR, FindingCategory.CORRECTNESS, 12, 12)
                        .withScenario("TEST the longest failure scenario of the three"));
        AgentAnswer db = answer("db", finding("db", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 12)
                .withScenario("TEST middle scenario"));
        List<List<AgentAnswer>> orders = List.of(List.of(security, correctness, db), List.of(security, db, correctness),
                List.of(correctness, security, db), List.of(correctness, db, security),
                List.of(db, security, correctness), List.of(db, correctness, security));

        for (List<AgentAnswer> order : orders) {
            List<Finding> findings = FindingMerge.merge(order, List.of()).findings();

            assertEquals(1, findings.size(), order.stream().map(AgentAnswer::agent).toList() + ": " + findings);
            Finding kept = findings.getFirst();
            assertEquals(new LineRange(10, 12), kept.range());
            assertEquals(Severity.MAJOR, kept.severity());
            assertEquals("TEST db message", kept.message());
            assertEquals("TEST the longest failure scenario of the three", kept.scenario());
            assertEquals("correctness,db,security", kept.agent());
        }
    }

    @Test
    void sameRuleDifferentCategoryIsOne() {
        Finding rules = finding("rules", Severity.MINOR, FindingCategory.RULES, 5, 5).withRule(".codespire");
        Finding style = finding("migrations", Severity.MINOR, FindingCategory.STYLE, 5, 6).withRule(".codespire");

        assertEquals(1, merged(answer("rules", rules), answer("migrations", style)).size());
    }

    @Test
    void differentCategoriesOnOneLineStayTwo() {
        List<Finding> findings = merged(
                answer("security", finding("security", Severity.MAJOR, FindingCategory.SECURITY, 10, 10)),
                answer("correctness", finding("correctness", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 10)));

        assertEquals(2, findings.size(), findings.toString());
    }

    @Test
    void otherPathStaysTwo() {
        Finding other = new Finding("src/OTHER.java", new LineRange(10, 12), Severity.MAJOR,
                FindingCategory.CORRECTNESS, "TEST other", null, null, "TEST scenario", "migrations");

        assertEquals(2, merged(
                answer("correctness", finding("correctness", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 12)),
                answer("migrations", other)).size());
    }

    @Test
    void adjacentNotOverlappingStaysTwo() {
        assertEquals(2, merged(
                answer("correctness", finding("correctness", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 11)),
                answer("migrations", finding("migrations", Severity.MINOR, FindingCategory.CORRECTNESS, 12, 13)))
                .size());
    }

    @Test
    void keepsTheHigherSeverityAndTheLongerScenario() {
        Finding major = finding("migrations", Severity.MAJOR, FindingCategory.CORRECTNESS, 10, 10)
                .withScenario("TEST short");
        Finding minor = finding("db", Severity.MINOR, FindingCategory.CORRECTNESS, 10, 10)
                .withScenario("TEST a much longer failure scenario");

        Finding kept = merged(answer("db", minor), answer("migrations", major)).getFirst();

        assertEquals(Severity.MAJOR, kept.severity());
        assertEquals("TEST migrations message", kept.message());
        assertEquals("TEST a much longer failure scenario", kept.scenario());
        assertEquals("db,migrations", kept.agent());
    }

    @Test
    void aBuiltInBlockerKeepsItsSeverity() {
        Finding blocker = finding("security", Severity.BLOCKER, FindingCategory.SECURITY, 7, 7);
        Finding repeated = finding("migrations", Severity.MINOR, FindingCategory.SECURITY, 7, 7);

        Finding kept = merged(answer("migrations", repeated), answer("security", blocker)).getFirst();

        assertEquals(Severity.BLOCKER, kept.severity());
        assertEquals("migrations,security", kept.agent());
    }

    @Test
    void tieGoesToTheBuiltIn() {
        Finding repository = finding("migrations", Severity.MAJOR, FindingCategory.CORRECTNESS, 3, 3);
        Finding combined = finding(null, Severity.MAJOR, FindingCategory.CORRECTNESS, 3, 3);
        Finding builtIn = finding("correctness", Severity.MAJOR, FindingCategory.CORRECTNESS, 3, 3);

        Finding kept = merged(answer("migrations", repository), answer(null, combined),
                answer("correctness", builtIn)).getFirst();
        Finding withoutBuiltIn = merged(answer("migrations", repository), answer(null, combined)).getFirst();

        assertEquals("TEST correctness message", kept.message());
        assertEquals("TEST null message", withoutBuiltIn.message(), "the combined call before a repository agent");
    }

    @Test
    void notesNameEachAgentAndCount() {
        ReviewResult result = FindingMerge.merge(List.of(
                answer("migrations", finding("migrations", Severity.MINOR, FindingCategory.CORRECTNESS, 1, 1)),
                answer("correctness"),
                answer("security", finding("security", Severity.MAJOR, FindingCategory.SECURITY, 5, 5),
                        finding("security", Severity.MINOR, FindingCategory.SECURITY, 9, 9))), List.of());

        assertEquals(List.of("Agents: `security` 2, `correctness` 0, `migrations` 1."), result.ruleNotes());
    }

    @Test
    void failedAgentsAreCarried() {
        List<FailedAgent> failed = List.of(new FailedAgent("tests", "no answer before the deadline"));

        ReviewResult result = FindingMerge.merge(List.of(answer("security")), failed);

        assertEquals(failed, result.failedAgents());
        assertTrue(result.ruleNotes().contains("Agent `tests` did not finish: no answer before the deadline."),
                result.ruleNotes().toString());
    }

    @Test
    void usageIsNull() {
        ReviewResult result = FindingMerge.merge(List.of(answer("security"), answer(null)), List.of());

        assertNull(result.usage(), "each call is charged on its own answer");
        assertEquals("TEST summary null", result.summary(), "the combined call's summary");
        assertFalse(result.truncated());
    }

    @Test
    void notesAndFilesAreUnionedWithoutDuplicates() {
        AgentAnswer first = new AgentAnswer("security", new ReviewResult(List.of(), "TEST", null)
                .withOmittedFiles(List.of("src/TEST-A.java")).withRuleNotes(List.of("TEST note")));
        AgentAnswer second = new AgentAnswer("tests", new ReviewResult(List.of(), "TEST", null)
                .withOmittedFiles(List.of("src/TEST-A.java", "src/TEST-B.java")).withRuleNotes(List.of("TEST note"))
                .withTruncated(true));

        ReviewResult result = FindingMerge.merge(List.of(first, second), List.of());

        assertEquals(List.of("src/TEST-A.java", "src/TEST-B.java"), result.omittedFiles());
        assertEquals("TEST note", result.ruleNotes().getFirst());
        assertEquals(2, result.ruleNotes().size(), result.ruleNotes().toString());
        assertTrue(result.truncated());
    }

    @Test
    void findingsAreSortedByPathThenLine() {
        List<Finding> findings = merged(
                answer("security", finding("security", Severity.MAJOR, FindingCategory.SECURITY, 30, 30)),
                answer("tests", finding("tests", Severity.MINOR, FindingCategory.TEST_COVERAGE, 4, 4)));

        assertEquals(List.of(4, 30), findings.stream().map(f -> f.range().startLine()).toList());
    }
}
