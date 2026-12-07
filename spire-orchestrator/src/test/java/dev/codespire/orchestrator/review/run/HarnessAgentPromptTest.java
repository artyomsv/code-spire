package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.PromptCatalog;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.llm.TemplateWithAdditions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review agents, increment 3: the prompt of one separate harness agent run, and of a judge-only lead. */
class HarnessAgentPromptTest {

    private static final String HEAD = "0123456789abcdef0123456789abcdef01234567";

    private static final TemplateWithAdditions REVIEW = TemplateWithAdditions.of(new PromptTemplate(PromptKind.REVIEW,
            "TEST-system: review like the repository asks.", "TEST-body {{diff}}"));

    private static final PromptTemplate RECONCILE = new PromptTemplate(PromptKind.RECONCILE,
            "TEST-reconcile-system: judge each one.", "TEST-reconcile-body {{prior_findings}}");

    private static final HarnessReviewPrompt.ReviewTarget TARGET =
            new HarnessReviewPrompt.ReviewTarget("TEST-WS", "TEST-REPO", 7L, HEAD, "TEST-main");

    private static final HarnessReviewPrompt.ReviewTarget WITH_AGENT = new HarnessReviewPrompt.ReviewTarget("TEST-WS",
            "TEST-REPO", 7L, HEAD, "TEST-main", List.of("agents-migrations.md"));

    private static String lens(String builtIn) {
        return PromptCatalog.lensWithAddition(AgentPrompts.lensKind(builtIn), "");
    }

    private static String agent(String name, String pathspec, boolean reReview) {
        return HarnessAgentPrompt.composeAgent(REVIEW, name.equals("migrations") ? WITH_AGENT : TARGET,
                new HarnessAgentPrompt.AgentRun(name, pathspec, reReview));
    }

    @Test
    void aBuiltInSeesOnlyItsLens() {
        String prompt = agent("tests", "", false);

        assertTrue(prompt.contains(lens("tests")), prompt);
        assertFalse(prompt.contains(lens("security")), "another built-in's lens is not this run's");
        assertTrue(prompt.contains("You are the tests reviewer. Set \"agent\": \"tests\" on every finding."), prompt);
        assertTrue(prompt.contains("3. Apply your one lens to every changed hunk"), prompt);
    }

    @Test
    void aRepositoryAgentHasNoBuiltInLens() {
        String prompt = agent("migrations", "", false);

        for (String builtIn : AgentPrompts.BUILT_IN_ORDER) {
            assertFalse(prompt.contains(lens(builtIn)), builtIn);
        }
    }

    @Test
    void aRepositoryAgentNamesItsOneFile() {
        String prompt = agent("migrations", "", false);

        assertTrue(prompt.contains("1a. Apply the repository agent in /inputs/agents-migrations.md: it is your only "
                + "lens."), prompt);
        assertFalse(prompt.contains("/inputs/agents-*.md"), "one file, not every agent's");
    }

    @Test
    void aPathspecNarrowsTheDiffCommand() {
        String prompt = agent("migrations", " -- ':(glob)db/**'", false);

        assertTrue(prompt.contains("git diff $(git merge-base refs/spire-base/TEST-main HEAD) HEAD -- ':(glob)db/**'\n"
                + "Report findings only on files this command lists; read any other file you need.\n"), prompt);
    }

    @Test
    void noPathspecIsTheWholeDiff() {
        String prompt = agent("security", "", false);

        assertTrue(prompt.contains("git diff $(git merge-base refs/spire-base/TEST-main HEAD) HEAD\n"), prompt);
        assertFalse(prompt.contains("Report findings only on files this command lists"), prompt);
    }

    @Test
    void anAgentPromptAsksForNoVerdicts() {
        String prompt = agent("security", "", true);

        assertFalse(prompt.contains("\"verdicts\""), "only the lead judges prior findings");
        assertTrue(prompt.contains("/inputs/reported-findings.md"), prompt);
        assertFalse(prompt.contains("/inputs/prior-findings.md"), prompt);
    }

    @Test
    void anAgentPromptUsesTheAgentSuffix() {
        String prompt = agent("correctness", "", false);

        assertTrue(prompt.contains(AgentPrompts.reviewSuffix()), "the findings contract asks for the agent");
        assertTrue(prompt.endsWith("Do not give a verdict. The verdict is decided from your findings.\n"), prompt);
    }

    @Test
    void anAgentKeepsItsOperatorAddition() {
        TemplateWithAdditions added = new TemplateWithAdditions(REVIEW.template(),
                new LensAdditions("", "", "", "- TEST-tests-addition"));

        String prompt = HarnessAgentPrompt.composeAgent(added, TARGET,
                new HarnessAgentPrompt.AgentRun("tests", "", false));

        assertTrue(prompt.contains("- TEST-tests-addition"), prompt);
    }

    @Test
    void aJudgeOnlyPromptAsksForVerdictsAndNoFindings() {
        String prompt = HarnessAgentPrompt.composeJudgeOnly(RECONCILE, TARGET);

        assertTrue(prompt.startsWith("TEST-reconcile-system: judge each one."), prompt);
        assertTrue(prompt.contains("\"verdicts\""), prompt);
        assertTrue(prompt.contains("/inputs/prior-findings.md"), prompt);
        assertTrue(prompt.contains("Report no new findings: leave findings empty."), prompt);
        for (String builtIn : AgentPrompts.BUILT_IN_ORDER) {
            assertFalse(prompt.contains(lens(builtIn)), builtIn);
        }
    }
}
