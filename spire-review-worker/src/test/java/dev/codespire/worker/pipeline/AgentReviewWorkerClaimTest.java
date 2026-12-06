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
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    /**
     * Review of PR #502, H-1: the answer was stored but its event never left this worker. The orchestrator sends the
     * command once more near the deadline, and the stored answer is announced without another call; the lost emit is
     * never turned into a failure.
     */
    @Test
    void aStoredAnswerWhoseEventWasLostIsReplayedWithoutPaying() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        emitFailure = new IllegalStateException("TEST broker gone");

        assertThrows(IllegalStateException.class, () -> worker.generate(command));
        assertTrue(emitted.isEmpty(), "no failure was announced in place of the stored answer");
        worker.generate(command); // the orchestrator's re-send

        assertEquals(1, prompts.size(), "one paid call");
        AgentReviewGenerated replayed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(1, replayed.findings());
        assertNotNull(replayed.usage(), "the usage is announced, so the call is charged");
        assertNull(replayed.failure());
    }

    // --- replay-only commands (review of PR #502, H-1): sent without the spend gate, so they must never pay ---

    /** With nothing stored, a replay-only command neither calls the model nor claims nor fails, even on a free slot. */
    @Test
    void aReplayOnlyCommandNeverCallsTheModel() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);

        worker.generate(command.toReplay());

        assertEquals(0, prompts.size(), "nothing stored: no call");
        assertTrue(emitted.isEmpty(), "and no failure in place of an answer a call may still store");
        worker.generate(command);
        assertEquals(1, prompts.size(), "it left no claim: the paid command still owns the free slot");
    }

    /**
     * The re-send while the call holds its claim, then the answer stored and its event lost: the replay-only command
     * that arrives during the call announces nothing, and a later one announces the stored answer with its usage.
     */
    @Test
    void aReplayOnlyCommandAnnouncesOnlyAStoredAnswer() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        duringCall = () -> worker.generate(command.toReplay()); // the call holds the claim; nothing is stored yet
        emitFailure = new IllegalStateException("TEST broker gone");

        assertThrows(IllegalStateException.class, () -> worker.generate(command));
        assertTrue(emitted.isEmpty(), "the replay during the call had nothing to announce");
        worker.generate(command.toReplay());

        assertEquals(1, prompts.size(), "one paid call");
        assertEquals(1, emitted.size());
        AgentReviewGenerated replayed = assertInstanceOf(AgentReviewGenerated.class, emitted.getFirst());
        assertEquals(1, replayed.findings());
        assertEquals(1, replayed.attempt());
        assertNotNull(replayed.usage(), "the usage is announced, so the call is charged");
        assertNull(replayed.failure());
    }

    // --- one call per attempt (review of PR #502, mole): a failure is kept, so only the next attempt calls again ---

    @Test
    void aDuplicateOfAFailedAttemptReplaysItsFailureWithoutACall() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        callFailure = new IllegalStateException("TEST provider down");
        worker.generate(command);
        callFailure = null;

        worker.generate(command); // a second copy of the same command, e.g. sent again before it was marked dispatched

        assertEquals(1, prompts.size(), "the duplicate made no second call");
        assertEquals(2, emitted.size());
        assertEquals(emitted.getFirst(), emitted.getLast(), "the same failure, re-announced");
    }

    @Test
    void aDuplicateOfANonRetryableTimeoutMakesNoCall() throws Exception {
        diffText = ReviewWorkerInputLimitFixture.largeDiff();
        limits = ReviewWorkerInputLimitFixture.LARGE_WINDOW;
        callFailure = ReviewWorkerInputLimitFixture.langChain4jTimeout();
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        worker.generate(command);
        callFailure = null;

        worker.generate(command);

        assertEquals(1, prompts.size(), "the orchestrator's retry limit is not bypassed");
        AgentReviewGenerated replayed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentReviewWorker.CALL_FAILED, replayed.failure());
        assertFalse(replayed.retryable());
    }

    @Test
    void onlyTheNextAttemptCallsAgain() {
        GenerateAgentReview first = command("security", ReviewDepth.THOROUGH, 1);
        callFailure = new IllegalStateException("TEST provider down");
        worker.generate(first);
        callFailure = null;

        worker.generate(attempt(first, 2));
        worker.generate(first); // a late copy of attempt 1

        assertEquals(2, prompts.size(), "attempt 2 called once; attempt 1 never again");
        AgentReviewGenerated second = assertInstanceOf(AgentReviewGenerated.class, emitted.get(1));
        assertEquals(2, second.attempt());
        assertNull(second.failure());
    }

    @Test
    void aReplayFindsTheLatestAttemptsAnswer() {
        GenerateAgentReview first = command("security", ReviewDepth.THOROUGH, 1);
        callFailure = new IllegalStateException("TEST provider down");
        worker.generate(first);
        callFailure = null;
        emitFailure = new IllegalStateException("TEST broker gone");
        assertThrows(IllegalStateException.class, () -> worker.generate(attempt(first, 2)));

        worker.generate(attempt(first, 2).toReplay());

        assertEquals(2, prompts.size());
        AgentReviewGenerated replayed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(2, replayed.attempt());
        assertEquals(1, replayed.findings());
        assertNull(replayed.failure());
    }

    @Test
    void anOverlappingDuplicateMakesNoSecondCall() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        duringCall = () -> worker.generate(command);

        worker.generate(command);

        assertEquals(1, prompts.size(), "the duplicate found the first delivery's live lease and paid for nothing");
        assertEquals(1, emitted.size(), "only the owner answers");
        assertEquals(1, assertInstanceOf(AgentReviewGenerated.class, emitted.getFirst()).findings());
    }

    /** Review of PR #502: a handler that died mid-call left its claim; after the lease, a copy settles, never calls. */
    @Test
    void anExpiredLeaseSettlesTheAttemptWithoutACall() {
        GenerateAgentReview command = command("security", ReviewDepth.THOROUGH, 1);
        idempotency.claimLeased(new CommentIdempotencyStore.Slot(REVIEW_ID, COMMIT, "LLM:agent:security#1"),
                worker.lease(), 1); // a handler that died mid-call

        worker.generate(command);
        assertEquals(0, prompts.size(), "within the lease nobody else calls");
        assertTrue(emitted.isEmpty());
        idempotency.lapseLeases();
        worker.generate(command);

        assertEquals(0, prompts.size(), "the dead handler's request may have been accepted: no second one");
        assertEquals(AgentClaims.OUTCOME_UNKNOWN,
                assertInstanceOf(AgentReviewGenerated.class, emitted.getLast()).failure());
    }
}
