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
 * {@link AgentReviewWorker} over hand-written fakes (review agents 2b): the PR and its diff, the context, a recording model
 * and an in-memory claim store, so the agent lane's tests need no database. The test classes extend it.
 */
abstract class AgentReviewWorkerFixture {

    static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    static final Instant NOW = Instant.parse("1970-01-02T00:00:00Z");
    static final String MIGRATIONS = "---\nkind: agent\nname: migrations\nrun: separate\n---\nTEST check locks.";
    static final String DOCS = "---\nkind: agent\nname: docs\n---\nTEST check the docs.";

    static final PullRequest PR = new PullRequest(REPO, 7L, "TEST pr", "TEST", "feature/t", "main",
            COMMIT, Author.of("TEST-id", "test", "Test"), "https://example.invalid");

    AgentReviewWorker worker;
    /** Runs once, inside the next model call: a second delivery of the command arriving while the first is paid for. */
    Runnable duringCall;
    InMemoryAgentClaims idempotency;
    List<IntegrationEvent> emitted;
    List<Prompt> prompts;
    List<ModelParams> params;
    String answer;
    RuntimeException callFailure;
    /** Thrown by the next emit, once: a worker that dies after storing its answer, before announcing it. */
    RuntimeException emitFailure;
    String diffText;
    /** The compare from the prior head (round-aware re-review, slice 2); blank reads as the same head. */
    String compareDiff;
    /** What the forge says of the prior head's ancestry: unknown unless a test says. */
    java.util.Optional<Boolean> ancestry = java.util.Optional.empty();

    /** The target branch head the forge reports (review of PR #535). */
    String targetHead = "ba5e000000000000000000000000000000000001";

    /** Stores {@link #targetHead} as the target head the posted review at {@code priorHead} saw. */
    void baseSeenAt(String priorHead) {
        idempotency.claim(REVIEW_ID, priorHead, ReviewBase.KEY);
        idempotency.markPosted(REVIEW_ID, priorHead, ReviewBase.KEY, targetHead);
    }
    DiffBudget.Limits limits;
    List<ContextItem> context;

    @BeforeEach
    void setUp() {
        idempotency = new InMemoryAgentClaims();
        emitted = new ArrayList<>();
        prompts = new ArrayList<>();
        params = new ArrayList<>();
        answer = answerWith("BLOCKER", "security");
        callFailure = null;
        compareDiff = "";
        diffText =ReviewWorkerInputLimitFixture.fileDiff("db/V1.sql", 3) + ReviewWorkerInputLimitFixture.fileDiff("src/A.java", 3);
        limits = DiffBudget.Limits.UNKNOWN;
        context = List.of(agentItem("migrations", MIGRATIONS), agentItem("docs", DOCS));
        worker = new AgentReviewWorker();
        worker.mapper = new ObjectMapper();
        worker.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        worker.promptLog = new PromptLog();
        worker.idempotency = idempotency;
        worker.timeoutSeconds = 600;
        worker.clock = Clock.fixed(NOW, ZoneOffset.UTC);
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                RuntimeException failure = emitFailure;
                emitFailure = null;
                if (failure != null) {
                    throw failure;
                }
                emitted.add(event);
            }
        };
        worker.contextReader = new AssembledContextReader() {
            @Override
            public List<ContextItem> load(String contextRef, int maxRepoAgents) {
                return context;
            }
        };
        worker.scm = scm();
        worker.llm = llm();
    }

    // --- fixtures ---

    ReviewResult storedAnswer(String agent, int run) {
        String key = AgentReviewWorker.keyOf(agent, run);
        return worker.read(idempotency.postedFor(REVIEW_ID, COMMIT).get(key), AgentReviewWorker.aad(REVIEW_ID, COMMIT, key));
    }

    static GenerateAgentReview command(String agent, ReviewDepth depth, int run) {
        return command(agent, depth, run, NOW.plusSeconds(3600));
    }

    static GenerateAgentReview command(String agent, ReviewDepth depth, int run, Instant notAfter) {
        return new GenerateAgentReview(REVIEW_ID, REPO, 7L, COMMIT, run, agent, 1, "TEST-context",
                new ReviewAgents(run, depth, 4), null, null, null, null, notAfter, null, null, false);
    }

    /** The orchestrator's next dispatch of {@code command}: the same entry as {@code attempt}. */
    static GenerateAgentReview attempt(GenerateAgentReview command, int attempt) {
        return new GenerateAgentReview(command.reviewId(), command.repo(), command.prId(), command.commit(), command.run(),
                command.agent(), attempt, command.contextRef(), command.agents(), command.priorRun(), command.verdicts(),
                command.reviewPrompt(), command.lensAdditions(), command.notAfter(), command.scmCredential(),
                command.llmCredential(), command.replayOnly());
    }

    /** A Thorough built-in agent's command with the repository's lens additions. */
    static GenerateAgentReview withLenses(String agent, LensAdditions additions) {
        return new GenerateAgentReview(REVIEW_ID, REPO, 7L, COMMIT, 1, agent, 1, "TEST-context",
                new ReviewAgents(1, ReviewDepth.THOROUGH, 4), null, null, null, additions, NOW.plusSeconds(3600), null,
                null, false);
    }

    /** Ten files of about 500 tokens each, so a window cuts the diff at a file boundary (AgentReviewPromptTest's). */
    static String manyFiles() {
        StringBuilder diff = new StringBuilder();
        for (int file = 0; file < 10; file++) {
            diff.append(ReviewWorkerInputLimitFixture.fileDiff("src/TEST-" + file + ".java", 120));
        }
        return diff.toString();
    }

    static ContextItem agentItem(String name, String body) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md", body, null);
    }

    static String answerWith(String severity, String agent) {
        return "{\"summary\":\"TEST summary\",\"findings\":[{\"path\":\"db/V1.sql\",\"line\":2,\"endLine\":2,"
                + "\"severity\":\"" + severity + "\",\"category\":\"CORRECTNESS\",\"message\":\"TEST lock\","
                + "\"scenario\":\"TEST a long lock blocks writes\""
                + (agent == null ? "" : ",\"agent\":\"" + agent + "\"") + "}]}";
    }

    WorkerScmClients scm() {
        DiffSource diffs = new DiffSource() {
            @Override
            public java.util.Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
                return ancestry;
            }

            @Override
            public String fetchBranchHead(RepoRef repo, String branch) {
                return targetHead;
            }

            @Override
            public ScmType type() {
                return ScmType.GITHUB;
            }

            @Override
            public String apiHost() {
                return "api.example.invalid";
            }

            @Override
            public PullRequest fetchPullRequest(RepoRef repo, long prId) {
                return PR;
            }

            @Override
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                return new Diff(commit, UnifiedDiffParser.parse(diffText), false);
            }

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                return compareDiff;
            }
        };
        return new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(diffs, new ReviewWorkerTest.RecordingSink());
            }
        };
    }

    WorkerLlmProvider llm() {
        LlmProvider provider = new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams sent) {
                prompts.add(prompt);
                params.add(sent);
                Runnable overlapping = duringCall;
                duringCall = null;
                if (overlapping != null) {
                    overlapping.run();
                }
                if (callFailure != null) {
                    return CompletableFuture.failedFuture(callFailure);
                }
                return CompletableFuture.completedFuture(new Completion(answer, ModelUsage.of("TEST-model", 10, 5)));
            }
        };
        return new WorkerLlmProvider() {
            @Override
            public LlmClient forCommand(GenerateAgentReview command) {
                return new LlmClient(provider, new ModelParams("TEST-model", 0.2, null), limits);
            }
        };
    }
}
