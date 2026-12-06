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
 * The shared prefix across workers (review agents 2b, review of PR #502): each worker builds only its own agent's
 * prompt, yet the agents of one slice send the same system and first user message at every window.
 */
class AgentReviewWorkerPromptTest extends AgentReviewWorkerFixture {

    // --- the shared prefix across workers (review of PR #502) ---

    /**
     * Each worker builds only its own command's prompt, yet two agents with one slice must send the same system and
     * first user message, with the diff the longest tail of the plan has room for, at every window.
     */
    @Test
    void separateAgentsShareThePrefixAtTheBudgetEdge() {
        context = List.of();
        diffText = manyFiles();
        LensAdditions longTests = new LensAdditions("", "", "", "- TEST check the tests. ".repeat(400));
        boolean edgeSeen = false;
        for (int window = 4_000; window <= 40_000; window += 100) {
            limits = new DiffBudget.Limits(window, null);
            worker.idempotency = new ReviewWorkerTest.InMemoryIdempotency();
            prompts.clear();
            worker.generate(withLenses("security", longTests));
            worker.generate(withLenses("tests", longTests));
            if (prompts.size() < 2) {
                continue; // this window cannot hold the long agent's prompt; a larger one follows
            }
            assertEquals(prompts.get(0).system(), prompts.get(1).system(), "window " + window);
            assertEquals(prompts.get(0).user(), prompts.get(1).user(), "window " + window);
            edgeSeen = edgeSeen || !aloneUser("security", longTests).equals(prompts.get(1).user());
        }
        assertTrue(edgeSeen, "no window put a file between the short and the long tail: the edge was not tested");
    }

    /**
     * Review of PR #502 (mole): a slice whose prompt has no room for its diff fails only its own agents. At some window
     * the whole diff beside a long tests lens has no room, while the migrations agent's path-scoped slice fits: the
     * migrations agent still builds and answers there.
     */
    @Test
    void anotherSlicesSizingFailureLeavesThisAgentAnswering() {
        context = List.of(agentItem("migrations", "---\nkind: agent\nname: migrations\npaths: [\"db/**\"]\n---\n"
                + "TEST check locks."));
        diffText = ReviewWorkerInputLimitFixture.fileDiff("db/V1.sql", 3) + manyFiles();
        LensAdditions longTests = new LensAdditions("", "", "", "- TEST check the tests. ".repeat(400));
        boolean isolated = false;
        for (int window = 2_000; window <= 40_000 && !isolated; window += 100) {
            limits = new DiffBudget.Limits(window, null);
            worker.idempotency = new ReviewWorkerTest.InMemoryIdempotency();
            prompts.clear();
            worker.generate(withLenses("tests", longTests));
            boolean testsHadNoRoom = prompts.isEmpty();
            worker.generate(withLenses("migrations", longTests));
            isolated = testsHadNoRoom && prompts.size() == 1;
        }
        assertTrue(isolated, "no window failed the whole-diff slice while the db slice fit");
        assertInstanceOf(AgentReviewGenerated.class, emitted.getLast());
        assertNull(((AgentReviewGenerated) emitted.getLast()).failure(), "the migrations agent answered");
    }

    /** The security agent's user message built for it alone, sized beside its own short tail only. */
    private String aloneUser(String agent, LensAdditions additions) {
        ReviewPromptBuilder.ReviewInput input = new ReviewPromptBuilder.ReviewInput(PR, UnifiedDiffParser.parse(diffText),
                List.of(), List.of());
        try {
            return AgentReviewPrompt.build(input, AgentReviewPrompt.Reviewer.builtIn(agent),
                    new ReviewPromptBuilder.Setup(ReviewPromptBuilder.review(null, additions), limits)).prompt().user();
        } catch (DiffBudget.NoRoomForDiff tooSmall) {
            return "";
        }
    }
}
