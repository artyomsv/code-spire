package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The review agents' wire messages (increment 2b): keyed by review, round-tripped with their discriminators, and the
 * merged answer goes on as a {@code ReviewGenerated} whose reconcile was already charged on the plan.
 */
class AgentReviewMessagesTest {

    private static final RepoRef REPO = new RepoRef("TEST-ws", "TEST-repo");
    private static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private static final ReviewResult RESULT = new ReviewResult(List.of(), "TEST-summary", null);

    @Test
    void everyNewEventIsKeyedByReviewId() {
        assertEquals(REVIEW_ID, EventKeys.of(new IntegrationEvent.AgentsPlanned(REVIEW_ID, 7L, "TEST-sha", 1,
                List.of("security"), true, null, null, "TEST-context", null)));
        assertEquals(REVIEW_ID, EventKeys.of(new IntegrationEvent.AgentReviewGenerated(REVIEW_ID, 7L, "TEST-sha", 1,
                "security", 1, 0, null, null, false)));
        assertEquals(REVIEW_ID, EventKeys.of(new IntegrationEvent.FindingsMerged(REVIEW_ID, 7L, "TEST-sha", 1,
                RESULT, null, List.of("security"))));
    }

    @Test
    void findingsMergedAsGeneratedHasNoReconcileUsage() {
        IntegrationEvent.FindingsMerged merged = new IntegrationEvent.FindingsMerged(REVIEW_ID, 7L, "TEST-sha", 2,
                RESULT, List.of(), List.of(""));

        IntegrationEvent.ReviewGenerated generated = merged.asGenerated();

        assertNull(generated.reconcileUsage(), "the reconcile was charged from AgentsPlanned");
        assertEquals(RESULT, generated.result());
        assertEquals("TEST-sha", generated.commit());
    }

    @Test
    void theCommandsRoundTrip() throws Exception {
        GenerateAgentReview agent = new GenerateAgentReview(REVIEW_ID, REPO, 7L, "TEST-sha", 2, "migrations", 1,
                "TEST-context", new ReviewAgents(2, ReviewDepth.STANDARD, 4), null, null, null, null,
                Instant.parse("1970-01-01T01:00:00Z"), "TEST-scm", "TEST-llm", false);
        MergeFindings merge = new MergeFindings(REVIEW_ID, REPO, 7L, "TEST-sha", 2, List.of("", "security"),
                List.of(new FailedAgent("tests", "no answer before the deadline")), null, null, "TEST-scm");

        ActionCommand agentBack = MAPPER.readValue(MAPPER.writeValueAsString(agent), ActionCommand.class);
        ActionCommand mergeBack = MAPPER.readValue(MAPPER.writeValueAsString(merge), ActionCommand.class);

        assertEquals(agent, agentBack);
        assertEquals(merge, mergeBack);
        assertTrue(agent.verdicts().isEmpty(), "null verdicts are none");
    }

    /** Review of PR #502, H-1: a command from before the field reads as a paid one; a replay carries no credential. */
    @Test
    void replayOnlyIsAbsentAsFalseAndCarriesNoCredential() throws Exception {
        GenerateAgentReview agent = new GenerateAgentReview(REVIEW_ID, REPO, 7L, "TEST-sha", 2, "migrations", 1,
                "TEST-context", new ReviewAgents(2, ReviewDepth.STANDARD, 4), null, null, null, null,
                Instant.parse("1970-01-01T01:00:00Z"), "TEST-scm", "TEST-llm", false);
        String older = MAPPER.writeValueAsString(agent).replace(",\"replayOnly\":false", "");

        GenerateAgentReview back = (GenerateAgentReview) MAPPER.readValue(older, ActionCommand.class);
        GenerateAgentReview replay = agent.toReplay();

        assertTrue(!older.contains("replayOnly") && !back.replayOnly(), "absent is a paid command, as before");
        assertTrue(replay.replayOnly());
        assertNull(replay.scmCredential());
        assertNull(replay.llmCredential());
        assertEquals(agent.attempt(), replay.attempt());
        assertEquals(replay, MAPPER.readValue(MAPPER.writeValueAsString(replay), ActionCommand.class));
    }

    @Test
    void theEventsRoundTrip() throws Exception {
        IntegrationEvent answer = new IntegrationEvent.AgentReviewGenerated(REVIEW_ID, 7L, "TEST-sha", 1, null, 2, 3,
                ModelUsage.of("TEST-model", 10, 5), "the call failed: TEST", true);

        assertEquals(answer, MAPPER.readValue(MAPPER.writeValueAsString(answer), IntegrationEvent.class));
    }
}
