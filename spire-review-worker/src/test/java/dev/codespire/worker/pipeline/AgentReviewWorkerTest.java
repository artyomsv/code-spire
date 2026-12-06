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
 * code and capped strictly, the combined group keeps the fail-closed cap, a redelivery never pays twice, an earlier
 * run's command fills only its own run's slot, an expired or unplanned command makes no call, and the stored answer is
 * encrypted and bound to its slot.
 */
class AgentReviewWorkerTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final Instant NOW = Instant.parse("1970-01-02T00:00:00Z");
    private static final String MIGRATIONS = "---\nkind: agent\nname: migrations\nrun: separate\n---\nTEST check locks.";
    private static final String DOCS = "---\nkind: agent\nname: docs\n---\nTEST check the docs.";

    private static final PullRequest PR = new PullRequest(REPO, 7L, "TEST pr", "TEST", "feature/t", "main",
            COMMIT, Author.of("TEST-id", "test", "Test"), "https://example.invalid");

    private AgentReviewWorker worker;
    /** Runs once, inside the next model call: a second delivery of the command arriving while the first is paid for. */
    private Runnable duringCall;
    private ReviewWorkerTest.InMemoryIdempotency idempotency;
    private List<IntegrationEvent> emitted;
    private List<Prompt> prompts;
    private List<ModelParams> params;
    private String answer;
    private RuntimeException callFailure;
    private String diffText;
    private DiffBudget.Limits limits;
    private List<ContextItem> context;

    @BeforeEach
    void setUp() {
        idempotency = new ReviewWorkerTest.InMemoryIdempotency();
        emitted = new ArrayList<>();
        prompts = new ArrayList<>();
        params = new ArrayList<>();
        answer = answerWith("BLOCKER", "security");
        callFailure = null;
        diffText = ReviewWorkerInputLimitFixture.fileDiff("db/V1.sql", 3) + ReviewWorkerInputLimitFixture.fileDiff("src/A.java", 3);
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
        assertFalse(idempotency.postedFor(REVIEW_ID, COMMIT).containsKey("LLM:agent:security#1"),
                "the claim stays open for that dispatch");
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

    // --- fixtures ---

    private ReviewResult storedAnswer(String agent, int run) {
        String key = AgentReviewWorker.keyOf(agent, run);
        return worker.read(idempotency.postedFor(REVIEW_ID, COMMIT).get(key), AgentReviewWorker.aad(REVIEW_ID, COMMIT, key));
    }

    private static GenerateAgentReview command(String agent, ReviewDepth depth, int run) {
        return command(agent, depth, run, NOW.plusSeconds(3600));
    }

    private static GenerateAgentReview command(String agent, ReviewDepth depth, int run, Instant notAfter) {
        return new GenerateAgentReview(REVIEW_ID, REPO, 7L, COMMIT, run, agent, 1, "TEST-context",
                new ReviewAgents(run, depth, 4), null, null, null, null, notAfter, null, null);
    }

    /** A Thorough built-in agent's command with the repository's lens additions. */
    private static GenerateAgentReview withLenses(String agent, LensAdditions additions) {
        return new GenerateAgentReview(REVIEW_ID, REPO, 7L, COMMIT, 1, agent, 1, "TEST-context",
                new ReviewAgents(1, ReviewDepth.THOROUGH, 4), null, null, null, additions, NOW.plusSeconds(3600), null,
                null);
    }

    /** Ten files of about 500 tokens each, so a window cuts the diff at a file boundary (AgentReviewPromptTest's). */
    private static String manyFiles() {
        StringBuilder diff = new StringBuilder();
        for (int file = 0; file < 10; file++) {
            diff.append(ReviewWorkerInputLimitFixture.fileDiff("src/TEST-" + file + ".java", 120));
        }
        return diff.toString();
    }

    private static ContextItem agentItem(String name, String body) {
        return new ContextItem(ContextItem.AGENT, ".codespire.d/" + name + ".md", body, null);
    }

    private static String answerWith(String severity, String agent) {
        return "{\"summary\":\"TEST summary\",\"findings\":[{\"path\":\"db/V1.sql\",\"line\":2,\"endLine\":2,"
                + "\"severity\":\"" + severity + "\",\"category\":\"CORRECTNESS\",\"message\":\"TEST lock\","
                + "\"scenario\":\"TEST a long lock blocks writes\""
                + (agent == null ? "" : ",\"agent\":\"" + agent + "\"") + "}]}";
    }

    private WorkerScmClients scm() {
        DiffSource diffs = new DiffSource() {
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
                return "";
            }
        };
        return new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(diffs, new ReviewWorkerTest.RecordingSink());
            }
        };
    }

    private WorkerLlmProvider llm() {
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
