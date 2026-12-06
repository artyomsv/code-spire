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
 * One separate review agent's call on the agent lane (review agents, increment 2b, Task 4): its findings are tagged in
 * code and capped strictly, the combined group keeps the fail-closed cap, and an expired or unplanned command or a failed
 * call answers with its reason.
 */
class AgentReviewWorkerTest extends AgentReviewWorkerFixture {

    // --- tags and caps ---

    @Test
    void aSeparateAgentsFindingsAreTaggedInCode() {
        answer = answerWith("MINOR", "security");

        worker.generate(command("migrations", ReviewDepth.ECONOMY, 1));

        assertEquals("migrations", storedAnswer("migrations", 1).findings().getFirst().agent(),
                "the tag is the agent the run was for, not what the model wrote");
    }

    @Test
    void aSeparateRepositoryAgentIsCappedStrictly() {
        worker.generate(command("migrations", ReviewDepth.ECONOMY, 1));

        assertEquals(Severity.MINOR, storedAnswer("migrations", 1).findings().getFirst().severity(),
                "a non-blocking repository agent's BLOCKER is MINOR, whatever the model tagged");
    }

    @Test
    void aBuiltInSeparateRunIsNotCapped() {
        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        ReviewResult stored = storedAnswer("security", 1);
        assertEquals(Severity.BLOCKER, stored.findings().getFirst().severity());
        assertEquals("security", stored.findings().getFirst().agent());
        assertTrue(params.getFirst().cacheSharedPrefix(), "a separate agent marks its shared prefix");
        assertNotNull(prompts.getFirst().tail(), "its own text is the last message");
    }

    @Test
    void theCombinedGroupKeepsTheFailClosedCap() {
        answer = answerWith("BLOCKER", null);

        worker.generate(command(null, ReviewDepth.ECONOMY, 1));

        ReviewResult stored = storedAnswer(null, 1);
        assertEquals(Severity.MINOR, stored.findings().getFirst().severity(),
                "docs shares the combined call, so an untagged finding is capped as a repository agent's");
        assertNull(stored.findings().getFirst().agent(), "the combined call's tag is never set in code");
        assertFalse(params.getFirst().cacheSharedPrefix(), "the combined call writes no cache");
        assertNull(prompts.getFirst().tail());
    }

    // --- refusals and failures ---

    @Test
    void anExpiredCommandMakesNoCall() {
        worker.generate(command("security", ReviewDepth.THOROUGH, 1, NOW.plusSeconds(100)));

        AgentReviewGenerated failed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentReviewWorker.EXPIRED, failed.failure());
        assertNull(failed.usage());
        assertEquals(0, prompts.size());
    }

    @Test
    void anUnplannedAgentFails() {
        worker.generate(command("security", ReviewDepth.ECONOMY, 1));

        AgentReviewGenerated failed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentReviewWorker.NOT_PLANNED, failed.failure());
        assertFalse(failed.retryable());
        assertEquals(0, prompts.size());
    }

    @Test
    void aRetryableFailureSaysSo() throws Exception {
        callFailure = (RuntimeException) Class.forName("dev.langchain4j.exception.RateLimitException")
                .getConstructor(String.class).newInstance("TEST 429 from the LLM provider");

        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        AgentReviewGenerated failed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertTrue(failed.failure().startsWith(AgentReviewWorker.CALL_FAILED), failed.failure());
        assertTrue(failed.retryable(), "a 429 may pass on the second dispatch");
        assertEquals(new AgentClaims.StoredFailure(1, true, AgentReviewWorker.CALL_FAILED),
                AgentClaims.failureOf(idempotency.postedFor(REVIEW_ID, COMMIT).get("LLM:agent:security#1")).orElseThrow(),
                "the claim keeps attempt 1's failure; only the second dispatch, attempt 2, takes it again");
    }

    /** Review of PR #502, M-1: an exception's text stays in the worker log; the event carries a fixed category. */
    @Test
    void anExceptionsTextNeverReachesTheFailure() {
        callFailure = new IllegalStateException("TEST-SECRET sk-TEST-0000 leaked by a provider");

        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        AgentReviewGenerated failed = assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertEquals(AgentReviewWorker.CALL_FAILED, failed.failure());
        assertFalse(failed.failure().contains("TEST-SECRET"), failed.failure());
    }

    @Test
    void aLargePromptTimeoutIsNotRetryable() throws Exception {
        diffText = ReviewWorkerInputLimitFixture.largeDiff();
        limits = ReviewWorkerInputLimitFixture.LARGE_WINDOW;
        callFailure = ReviewWorkerInputLimitFixture.langChain4jTimeout();

        worker.generate(command("security", ReviewDepth.THOROUGH, 1));

        assertFalse(assertInstanceOf(AgentReviewGenerated.class, emitted.getLast()).retryable(),
                "a large call's timeout must not be re-sent");
    }
}
