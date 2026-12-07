package dev.codespire.llm;

import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.HarnessAgentEntry;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3, Decision 3: the input files of one harness agent run. */
class HarnessEntryInputsTest {

    private static final PullRequest PR = new PullRequest(new RepoRef("TEST-work", "app"), 7, "TEST-TITLE",
            "TEST-DESCRIPTION", "TEST-source", "main", "a".repeat(40), Author.of("TEST-id", "TEST-user", "TEST-user"),
            "https://forge.example.test/TEST-work/app/pull/7");

    private static final HarnessReviewInputFiles.Prior PRIOR = new HarnessReviewInputFiles.Prior("b".repeat(40),
            List.of(new PriorFinding("src/A.java", 3, Severity.MAJOR, "TEST-PRIOR-FINDING", "TEST-thread-1")),
            Map.of(), true);

    private static ContextItem agent(String name, String header) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md",
                "---\nkind: agent\nname: " + name + "\n" + header + "---\nTEST check " + name + ".", null);
    }

    private static final List<ContextItem> CONTEXT = List.of(
            new ContextItem(ContextItem.RULE, ".codespire", "- TEST main rule", null),
            new ContextItem(ContextItem.RULE, ".codespire.d/web.md", "---\npaths: [\"web/**\"]\n---\n- TEST web", null),
            agent("migrations", "paths: [\"db/**\"]\nblocking: true\n"), agent("api", ""),
            agent("docs", "run: combined\n"));

    private static HarnessEntryInputs.Review review(ReviewDepth depth) {
        return new HarnessEntryInputs.Review(PR, CONTEXT, AgentPlan.forApi(depth, CONTEXT));
    }

    private static List<String> names(HarnessEntryInputs.Built built) {
        return built.inputs().files().stream().map(HarnessReviewInputs.InputFile::name).toList();
    }

    @Test
    void aSeparateBuiltInGetsNoAgentFile() {
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("tests", 1), null);

        assertEquals(List.of("context.md", "rules-codespire.md", "rules-web.md"), names(built));
    }

    @Test
    void aSeparateRepositoryAgentGetsOnlyItsOwnFile() {
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(review(ReviewDepth.STANDARD),
                HarnessAgentEntry.of("migrations", 1), null);

        assertEquals(List.of("context.md", "rules-codespire.md", "rules-web.md", "agents-migrations.md"), names(built));
        assertEquals(List.of("db/**"), built.entry().paths());
        assertEquals(List.of(), built.notes());
    }

    @Test
    void theLeadGetsTheCombinedAgentsOnly() {
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(review(ReviewDepth.STANDARD),
                HarnessAgentEntry.lead(1), null);

        assertEquals(List.of("context.md", "rules-codespire.md", "rules-web.md", "agents-docs.md"), names(built));
        assertFalse(built.judgeOnly());
    }

    @Test
    void aSeparateEntryGetsReportedFindingsOnly() {
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("security", 1), PRIOR);

        assertTrue(names(built).contains(HarnessReviewInputs.REPORTED_FINDINGS), names(built).toString());
        assertFalse(names(built).contains(HarnessReviewInputs.PRIOR_FINDINGS));
        String reported = built.inputs().asMap().get(HarnessReviewInputs.REPORTED_FINDINGS);
        assertTrue(reported.contains("- src/A.java:3 — TEST-PRIOR-FINDING"), reported);
        assertFalse(reported.contains("1."), "no numbers to judge by");
    }

    @Test
    void theLeadOfAReReviewGetsPriorFindings() {
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(review(ReviewDepth.STANDARD),
                HarnessAgentEntry.lead(1), PRIOR);

        assertTrue(names(built).contains(HarnessReviewInputs.PRIOR_FINDINGS));
        assertFalse(names(built).contains(HarnessReviewInputs.REPORTED_FINDINGS));
    }

    @Test
    void everyEntryGetsEveryRuleFile() {
        for (HarnessAgentEntry entry : List.of(HarnessAgentEntry.lead(1), HarnessAgentEntry.of("security", 1),
                HarnessAgentEntry.of("migrations", 1))) {
            List<String> names = names(HarnessEntryInputs.of(review(ReviewDepth.THOROUGH), entry, null));
            assertTrue(names.containsAll(List.of("rules-codespire.md", "rules-web.md")), names.toString());
        }
    }

    @Test
    void anUnplannedEntryIsRefused() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> HarnessEntryInputs.of(review(ReviewDepth.STANDARD), HarnessAgentEntry.of("security", 1), null));
        assertEquals(HarnessEntryInputs.NOT_PLANNED, refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> HarnessEntryInputs.of(new HarnessEntryInputs.Review(PR,
                List.of(), AgentPlan.forApi(ReviewDepth.THOROUGH, List.of())), HarnessAgentEntry.lead(1), null),
                "a first review with no combined group has no lead");
    }

    @Test
    void capAgentsAreTheEntrysOwn() {
        assertEquals(Map.of(), HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("security", 1), null).capAgents());
        assertEquals(Map.of("migrations", true), HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("migrations", 1), null).capAgents());
        assertEquals(Map.of("api", false), HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.of("api", 1), null).capAgents());
        assertEquals(Map.of("docs", false), HarnessEntryInputs.of(review(ReviewDepth.THOROUGH),
                HarnessAgentEntry.lead(1), null).capAgents());
    }

    @Test
    void aJudgeOnlyLeadIsMarked() {
        HarnessEntryInputs.Review allSeparate = new HarnessEntryInputs.Review(PR, List.of(),
                AgentPlan.forApi(ReviewDepth.THOROUGH, List.of()));

        assertTrue(HarnessEntryInputs.of(allSeparate, HarnessAgentEntry.lead(1), PRIOR).judgeOnly());
    }

    @Test
    void anUnsafeGlobIsNamedInTheNotes() {
        List<ContextItem> context = List.of(agent("odd", "paths: [\"a b/**\"]\n"));
        HarnessEntryInputs.Built built = HarnessEntryInputs.of(new HarnessEntryInputs.Review(PR, context,
                AgentPlan.forApi(ReviewDepth.STANDARD, context)), HarnessAgentEntry.of("odd", 1), null);

        assertEquals(List.of("Agent `odd` reviewed the whole change: its paths cannot be passed to git as they are."),
                built.notes());
    }
}
