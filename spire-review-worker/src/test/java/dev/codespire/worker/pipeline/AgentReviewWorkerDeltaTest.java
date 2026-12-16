package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewRound;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From round 2 each agent call reads its slice of the change since the last reviewed head (round-aware, slice 2). */
class AgentReviewWorkerDeltaTest extends AgentReviewWorkerFixture {

    private static final String PRIOR = "aaa1111111111111111111111111111111111111";
    private static final PriorRun COMPLETE = new PriorRun(PRIOR, null, List.of()).withComplete(true);
    private static final ReviewRound ROUND3 = new ReviewRound(3, 3, ReviewRound.NO_LIMIT);
    private static final String DB_AGENT = "---\nkind: agent\nname: dbcheck\nrun: separate\npaths: [\"db/**\"]\n"
            + "---\nTEST check the migrations.";

    @BeforeEach
    void aDeltaOnlyInSrc() {
        ancestry = java.util.Optional.of(true);
        baseSeenAt(PRIOR);
        diffText = """
                diff --git a/db/V1.sql b/db/V1.sql
                --- a/db/V1.sql
                +++ b/db/V1.sql
                @@ -1,1 +1,2 @@
                 TEST d0
                +TEST d1 reviewed in round 1
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 TEST a0
                +TEST a1 changed since the prior head
                """;
        compareDiff = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 TEST a0
                +TEST a1 changed since the prior head
                """;
    }

    private static GenerateAgentReview inRound(String agent, ReviewDepth depth, ReviewRound round) {
        return new GenerateAgentReview(REVIEW_ID, REPO, 7L, COMMIT, 1, agent, 1, "TEST-context",
                new ReviewAgents(1, depth, 4), COMPLETE, null, null, null, NOW.plusSeconds(3600), null, null, false,
                round);
    }

    private Prompt onlyPrompt() {
        assertEquals(1, prompts.size());
        return prompts.getFirst();
    }

    @Test
    void aSeparateAgentReadsOnlyTheDeltaWithTheSeveritySentence() {
        worker.generate(inRound("security", ReviewDepth.THOROUGH, ROUND3));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST a1 changed since the prior head"), prompt.user());
        assertFalse(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertTrue(prompt.system().contains("reviewed before, at commit " + PRIOR + "."), prompt.system());
        assertTrue(prompt.system().endsWith(RoundPrompts.SEVERITY), prompt.system());
    }

    /** Review of PR #536: the stored answer the merge reads names the head the agent read the delta from. */
    @Test
    void aStoredAgentAnswerKeepsTheHeadItReadTheDeltaFrom() {
        worker.generate(inRound("security", ReviewDepth.THOROUGH, ROUND3));

        assertEquals(PRIOR, storedAnswer("security", 1).deltaFrom());
    }

    @Test
    void aStoredAgentAnswerOfAFullReadNamesNoHead() {
        worker.generate(inRound("security", ReviewDepth.THOROUGH, null));

        assertNull(storedAnswer("security", 1).deltaFrom());
    }

    @Test
    void theCombinedGroupReadsTheDeltaToo() {
        worker.generate(inRound(null, ReviewDepth.ECONOMY, ROUND3));

        Prompt prompt = onlyPrompt();
        assertFalse(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertTrue(prompt.system().endsWith(RoundPrompts.SEVERITY), prompt.system());
    }

    @Test
    void twoAgentsOfOneSliceSendTheSamePrefix() {
        worker.generate(inRound("security", ReviewDepth.THOROUGH, ROUND3));
        worker.generate(inRound("tests", ReviewDepth.THOROUGH, ROUND3));

        assertEquals(2, prompts.size());
        assertEquals(prompts.get(0).system(), prompts.get(1).system());
        assertEquals(prompts.get(0).user(), prompts.get(1).user());
    }

    @Test
    void aPathLimitedAgentWithNoChangedFileReadsItsWholeSlice() {
        context = List.of(agentItem("dbcheck", DB_AGENT));

        worker.generate(inRound("dbcheck", ReviewDepth.THOROUGH, ROUND3));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
        assertTrue(prompt.system().endsWith(RoundPrompts.SEVERITY), prompt.system());
    }

    /** A force push: each agent reads only what changed in the pull request since it was reviewed (force-push design). */
    @Test
    void aForcePushReadsOnlyWhatChangedInThePullRequest() {
        ancestry = java.util.Optional.of(false);
        compareDiff = diffText.replace("+TEST a1 changed since the prior head", "+TEST a1 as reviewed in round 1");

        worker.generate(inRound("security", ReviewDepth.THOROUGH, ROUND3));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST a1 changed since the prior head"), prompt.user());
        assertFalse(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertTrue(prompt.system().contains("reviewed before, at commit " + PRIOR + "."), prompt.system());
    }

    /** Review of PR #535: with no target head kept for the prior head, a moved-back base cannot be ruled out. */
    @Test
    void noKeptTargetHeadReadsTheWholeChange() {
        idempotency.slots.clear();

        worker.generate(inRound("security", ReviewDepth.THOROUGH, ROUND3));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }

    @Test
    void noRoundReadsTheWholeChangeAsToday() {
        worker.generate(inRound("security", ReviewDepth.THOROUGH, null));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST d1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }
}
