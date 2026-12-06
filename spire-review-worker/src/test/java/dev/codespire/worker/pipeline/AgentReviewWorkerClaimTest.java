package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateAgentReview;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.llm.AgentReviewPrompt;
import dev.codespire.llm.DiffBudget;
import dev.codespire.llm.ReviewPromptBuilder;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The agent lane's claims (review agents 2b, review of PR #502): a redelivery replays the stored answer without paying,
 * an earlier run's command fills only its own slot, the stored answer is encrypted and bound, an overlapping duplicate
 * makes no second call, and a dead owner's expired lease lets a later delivery answer.
 */
class AgentReviewWorkerClaimTest extends AgentReviewWorkerFixture {

    // --- claims ---

    @Test
    void aRedeliveryReEmitsWithoutPaying() {
        worker.generate(command("security", ReviewDepth.THOROUGH, 1));
        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        assertEquals(1, prompts.size(), "the second command makes no model call");
        assertEquals(emitted.getFirst(), emitted.getLast());
        assertEquals(1, assertInstanceOf(AgentReviewGenerated.class, emitted.getLast()).findings());
    }

    @Test
    void anEarlierRunsCommandDoesNotFillThisRun() {
        worker.generate(command(null, ReviewDepth.ECONOMY, 1)); // run 1's command, still queued after run 2 started

        assertTrue(idempotency.postedFor(REVIEW_ID, COMMIT).containsKey("LLM:combined#1"));
        assertFalse(idempotency.postedFor(REVIEW_ID, COMMIT).containsKey("LLM:combined#2"),
                "run 2's combined slot stays empty, so run 2's own command still pays and answers");
        assertNotEquals(AgentReviewWorker.keyOf(null, 1), AgentReviewWorker.keyOf(null, 2));
        assertEquals("LLM:agent:security#2", AgentReviewWorker.keyOf("security", 2));
    }

    @Test
    void theStoredAnswerIsEncryptedAndBound() {
        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        String stored = idempotency.postedFor(REVIEW_ID, COMMIT).get("LLM:agent:security#1");
        assertFalse(stored.startsWith("{"), "the stored answer is not JSON in the clear");
        assertNull(worker.read(stored, AgentReviewWorker.aad(REVIEW_ID, COMMIT, "LLM:agent:tests#1")),
                "another slot's AAD cannot read it");
    }

    // --- one live handler per slot (review of PR #502) ---

    @Test
    void anOverlappingDuplicateMakesNoSecondCall() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        duringCall = () -> worker.generate(command);

        worker.generate(command);

        assertEquals(1, prompts.size(), "the duplicate found the first delivery's live lease and paid for nothing");
        assertEquals(1, emitted.size(), "only the owner answers");
        assertEquals(1, assertInstanceOf(AgentReviewGenerated.class, emitted.getFirst()).findings());
    }

    @Test
    void anExpiredLeaseLetsALaterDeliveryClaim() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        idempotency.claimLeased(new CommentIdempotencyStore.Slot(REVIEW_ID, COMMIT, "LLM:agent:security#1"),
                worker.lease()); // a handler that died mid-call

        worker.generate(command);
        assertEquals(0, prompts.size(), "within the lease nobody else calls");
        assertTrue(emitted.isEmpty());
        idempotency.lapseLeases();
        worker.generate(command);

        assertEquals(1, prompts.size(), "after the lease a later delivery owns the slot and answers");
        assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
    }
}
