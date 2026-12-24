package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Claim slots that are not posted inline comments never reach the recovered inline list. */
class InlineRecoveryTest {

    /** Review agents 2b: each agent's call claims its own slot on the same review and commit as the posted comments. */
    @Test
    void agentClaimsAreNotInlineComments() {
        assertFalse(InlineRecovery.isInline(AgentReviewWorker.agentKey("security", 1)));
        assertFalse(InlineRecovery.isInline(AgentReviewWorker.agentKey("migrations", 2)));
        assertFalse(InlineRecovery.isInline(AgentReviewWorker.combinedKey(1)));

        List<CommentsPosted.PostedInline> posted = new ArrayList<>();
        InlineRecovery.recover(Map.of("LLM:agent:security#1", "TEST-stored", "LLM:combined#1", "TEST-stored-2",
                "src/A.java:3", "TEST-comment-1"), posted);

        assertEquals(List.of("TEST-comment-1"), posted.stream().map(CommentsPosted.PostedInline::threadRef).toList());
    }

    /** The form a review was sent in is a claim beside the posted comments (artyomsv/code-spire#727). */
    @Test
    void theFormOfAReviewIsNotAnInlineComment() {
        assertFalse(InlineRecovery.isInline(ReviewForm.KEY));
    }

    /** Review agents 3: a harness agent run's stored answer, verdicts and facts are not posted comments. */
    @Test
    void harnessAgentClaimsAreNotInlineComments() {
        dev.codespire.contract.review.HarnessAgentEntry entry =
                dev.codespire.contract.review.HarnessAgentEntry.of("tests", 1);
        for (String key : List.of(HarnessAgentClaims.keyOf("security", 1), HarnessAgentClaims.keyOf(null, 1),
                HarnessAgentClaims.verdictsKey(1), HarnessAgentClaims.agentsKey(1, entry),
                HarnessAgentClaims.notesKey(1, entry), HarnessAgentClaims.judgeOnlyKey(1))) {
            assertFalse(InlineRecovery.isInline(key), key);
        }
        assertEquals("harness:agent:security#1", HarnessAgentClaims.keyOf("security", 1));
        assertEquals("harness:lead#1", HarnessAgentClaims.keyOf(null, 1));
    }
}
